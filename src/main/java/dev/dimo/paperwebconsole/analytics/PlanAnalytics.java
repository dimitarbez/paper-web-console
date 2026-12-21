package dev.dimo.paperwebconsole.analytics;

import java.nio.file.Path;
import java.sql.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;

/** Reads bounded aggregate reports only. The backing database is owned and migrated by Plan. */
public final class PlanAnalytics implements AutoCloseable {
    static final long DAY = 86_400_000L;
    private final Clock clock;
    private final Source source;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "paper-web-console-analytics"); t.setDaemon(true); return t;
    });
    // At most three windows exist; concurrent refreshes for a window share one query.
    private final Map<Integer,Cached<Report>> cache = new HashMap<>();
    private final Map<Integer,Cached<PlanRankings.Report>> rankingCache = new HashMap<>();
    record Cached<T>(long expires, CompletableFuture<T> report) {}
    record Database(Connection connection, String uuid) {}
    interface Source { Database open() throws Exception; }
    PlanAnalytics(Clock clock, Source source) { this.clock = clock; this.source = source; }
    static Connection readOnly(Path file) throws SQLException {
        Properties options = new Properties();
        options.setProperty("busy_timeout", "1500");
        Connection c = DriverManager.getConnection("jdbc:sqlite:" + file.toUri().toASCIIString() + "?mode=ro", options);
        try (Statement st = c.createStatement()) { st.execute("PRAGMA query_only=ON"); }
        catch (SQLException ex) { c.close(); throw ex; }
        return c;
    }
    public static int days(String value) {
        if (value == null || value.equals("7")) return 7;
        if (value.equals("30")) return 30;
        if (value.equals("90")) return 90;
        throw new IllegalArgumentException("Choose a 7, 30 or 90 day period.");
    }
    public synchronized CompletableFuture<Report> report(int days) {
        if (days != 7 && days != 30 && days != 90) throw new IllegalArgumentException("Unsupported reporting period.");
        long now = clock.millis();
        var old = cache.get(days);
        if (old != null && (!old.report.isDone() || old.expires > now)) return old.report;
        var future = CompletableFuture.supplyAsync(() -> {
            try {
                Database db = source.open();
                try (Connection c = db.connection()) { return query(c, db.uuid(), now, days); }
            } catch (Unavailable ex) { return Report.unavailable(ex.getMessage(), now, days); }
            catch (Exception | LinkageError ex) { return Report.unavailable("Plan history could not be read. Check the installed Plan version, database and server identity.", now, days); }
        }, worker);
        cache.put(days, new Cached<>(expiry(now), future));
        return future;
    }
    public synchronized CompletableFuture<PlanRankings.Report> rankings(int days) {
        if (days != 7 && days != 30 && days != 90) throw new IllegalArgumentException("Unsupported ranking period.");
        long now = clock.millis();
        var old = rankingCache.get(days);
        if (old != null && (!old.report.isDone() || old.expires > now)) return old.report;
        var result = CompletableFuture.supplyAsync(() -> {
            try {
                Database db = source.open();
                try (Connection c = db.connection()) { return PlanRankings.query(c, db.uuid(), now, days); }
            } catch (Unavailable ex) {
                return PlanRankings.Report.unavailable(ex.getMessage(), now, days);
            } catch (Exception | LinkageError ex) {
                return PlanRankings.Report.unavailable("Rankings could not read Plan’s local history. Check the Plan version and database.", now, days);
            }
        }, worker);
        rankingCache.put(days, new Cached<>(expiry(now), result));
        return result;
    }

    private static long expiry(long now) { return Math.min(now + 60_000, (Math.floorDiv(now,DAY)+1)*DAY); }

    @Override public synchronized void close() { cache.clear(); rankingCache.clear(); worker.shutdownNow(); }
    static class Unavailable extends Exception { Unavailable(String reason) { super(reason); } }
    public record Report(boolean available, String message, long generatedAt, int days, long start, long today,
                         String zone, List<Day> daily, Totals totals, Comparison comparison, Cohort retention,
                         Cohort priorRetention, Modes modes, List<HeatSlot> heatmap) {
        static Report unavailable(String message, long now, int days) {
            return new Report(false, message, now, days, 0, 0, "UTC", List.of(), null, null, null, null, null, List.of());
        }
    }

    public record Visits(long players, long firstTime, long returning, long unknown, long sessions, long playMs,
                         long afkMs, long kills, long deaths) {}
    public record Telemetry(long samples, Double tps, Double lowestTps, long measuredTps, long lowTps, long severeTps,
                            Double cpu, Double ramMiB, Integer peakOnline) {}
    public record Day(long date, boolean covered, Visits visits, Telemetry performance) {}
    public record Totals(long uniquePlayers, long firstTime, long returning, long unknown, long sessions, long playMs,
                         long afkMs, long kills, long deaths, long performanceSamples, long measuredTps,
                         long lowTps, long severeTps, int daysSampled, int daysLow, Double meanTps,
                         Double meanCpu, Double meanRam, Integer peakOnline) {}
    public record Comparison(long start, long end, boolean hasEarlierHistory, Totals prior) {}
    public record Cohort(long eligible, long returned) {}
    public record Modes(long survival, long creative, long adventure, long spectator) {}
    public record HeatSlot(int weekday, int startHour, int occurrences, long starts) {}

    private static PreparedStatement statement(Connection c, String sql, Object... params) throws SQLException {
        var p = c.prepareStatement(sql);
        try {
            for (int i = 0; i < params.length; i++) p.setObject(i + 1, params[i]);
            return p;
        } catch (SQLException e) {
            p.close();
            throw e;
        }
    }

    // Session duration belongs to its UTC start day, and is known only for closed sessions.
    private static final String FILTER = "s.server_id=? AND s.session_start>=? AND s.session_start<? "
        + "AND s.session_end>=s.session_start AND s.session_end<=?";
    private static final String DUR = "s.session_end-s.session_start";
    private static final String AFK = "min(max(coalesce(s.afk_time,0),0),s.session_end-s.session_start)";
    private static final String REGISTRATIONS = """
        registrations AS (
            SELECT user_id, min(registered) AS joined FROM plan_user_info
            WHERE server_id=? AND registered>0 GROUP BY user_id
        )
        """;
    private static final int LOW_TPS = 18;
    private static final int SEVERE_TPS = 10;

    private static Double decimal(ResultSet r, int i) throws SQLException {
        double v = r.getDouble(i);
        return r.wasNull() ? null : v;
    }

    private static Integer integer(ResultSet r, int i) throws SQLException {
        int v = r.getInt(i);
        return r.wasNull() ? null : v;
    }

    static Report query(Connection c, String uuid, long now, int days) throws SQLException, Unavailable {
        c.setAutoCommit(false);
        long today = Math.floorDiv(now, DAY) * DAY;
        long start = today - days * DAY;
        long previousStart = start - days * DAY;
        int server;
        try (var p = statement(c, "SELECT id FROM plan_servers WHERE uuid=? AND is_proxy=0 AND is_installed=1", uuid);
             var r = p.executeQuery()) {
            if (!r.next()) throw new Unavailable("No matching local Plan server history is available.");
            server = r.getInt(1);
        }
        Long coverageStart;
        try (var p = statement(c, """
            SELECT MIN(earliest) FROM (
                SELECT MIN(date) AS earliest FROM plan_tps WHERE server_id=? AND date BETWEEN 1 AND ?
                UNION ALL
                SELECT MIN(session_start) FROM plan_sessions WHERE server_id=? AND session_start BETWEEN 1 AND ?
            )
            """, server, now, server, now); var r = p.executeQuery()) {
            r.next();
            long first = r.getLong(1);
            coverageStart = r.wasNull() ? null : Math.floorDiv(first, DAY) * DAY;
        }

        var visits = dailyVisits(c, server, start, now);
        var perf = telemetry(c, server, previousStart, now);
        var current = totals(c, server, start, today, now, perf);
        var prior = totals(c, server, previousStart, start, now, perf);
        var daily = new ArrayList<Day>(days + 1);
        var empty = new Visits(0, 0, 0, 0, 0, 0, 0, 0, 0);
        for (long date = start; date <= today; date += DAY) {
            daily.add(new Day(date, coverageStart != null && date >= coverageStart,
                visits.getOrDefault(date, empty), perf.days.get(date)));
        }

        var retention = cohort(c, server, start - 7 * DAY, today - 7 * DAY, now);
        var previousRetention = cohort(c, server, previousStart - 7 * DAY, start - 7 * DAY, now);
        var modes = modes(c, server, start, today, now);
        var heat = heatmap(c, server, start, today, now, coverageStart);
        c.rollback();
        return new Report(true, "", now, days, start, today, "UTC", List.copyOf(daily), current,
            new Comparison(previousStart, start, coverageStart != null && coverageStart <= previousStart, prior),
            retention, previousRetention, modes, heat);
    }

    private static Map<Long, Visits> dailyVisits(Connection c, int server, long start, long now) throws SQLException {
        var result = new HashMap<Long, Visits>();
        String sql = "WITH " + REGISTRATIONS + ", visits AS (SELECT s.*, (session_start/86400000)*86400000 AS day FROM plan_sessions s WHERE "
            + FILTER + ") SELECT day,count(DISTINCT s.user_id),"
            + "count(DISTINCT CASE WHEN joined>=day AND joined<day+86400000 THEN s.user_id END),"
            + "count(DISTINCT CASE WHEN joined<day THEN s.user_id END),count(*),"
            + "sum(" + DUR + "),sum(" + AFK + "),sum(max(s.mob_kills,0)),sum(max(s.deaths,0)) "
            + "FROM visits s LEFT JOIN registrations USING(user_id) GROUP BY day";
        try (var p = statement(c, sql, server, server, start, now + 1, now); var r = p.executeQuery()) {
            while (r.next()) {
                long players = r.getLong(2), first = r.getLong(3), returning = r.getLong(4);
                result.put(r.getLong(1), new Visits(players, first, returning, players - first - returning,
                    r.getLong(5), r.getLong(6), r.getLong(7), r.getLong(8), r.getLong(9)));
            }
        }
        return result;
    }

    private record Measures(Telemetry telemetry, long cpuCount, long ramCount) {}
    private record Performance(Map<Long,Telemetry> days, Map<Long,Measures> measures) {}

    private static Performance telemetry(Connection c, int server, long start, long now) throws SQLException {
        var output = new Performance(new HashMap<>(), new HashMap<>());
        String sql = """
            SELECT (date/86400000)*86400000, count(*), avg(tps_value),min(tps_value),count(tps_value),
                   count(CASE WHEN tps_value<? THEN 1 END),count(CASE WHEN tps_value<? THEN 1 END),
                   avg(cpu_value),avg(ram_value),max(online_value),count(cpu_value),count(ram_value)
            FROM (
                SELECT date, CASE WHEN tps BETWEEN 0 AND 20 THEN tps END AS tps_value,
                       CASE WHEN cpu_usage BETWEEN 0 AND 100 THEN cpu_usage END AS cpu_value,
                       CASE WHEN ram_usage>=0 THEN ram_usage END AS ram_value,
                       CASE WHEN players_online>=0 THEN players_online END AS online_value
                FROM plan_tps WHERE server_id=? AND date BETWEEN ? AND ?
            ) GROUP BY 1
            """;
        try (var p = statement(c, sql, LOW_TPS, SEVERE_TPS, server, start, now); var r = p.executeQuery()) {
            while (r.next()) {
                long date = r.getLong(1);
                var t = new Telemetry(r.getLong(2), decimal(r, 3), decimal(r, 4), r.getLong(5), r.getLong(6),
                    r.getLong(7), decimal(r, 8), decimal(r, 9), integer(r, 10));
                output.days.put(date, t);
                output.measures.put(date, new Measures(t, r.getLong(11), r.getLong(12)));
            }
        }
        return output;
    }

    private static Totals totals(Connection c, int server, long start, long stop, long now, Performance perf) throws SQLException {
        String sql = "WITH " + REGISTRATIONS
            + ", players AS (SELECT s.user_id,count(*) AS visits,sum(" + DUR + ") AS duration,sum(" + AFK
            + ") AS afk,sum(max(s.mob_kills,0)) AS kills,sum(max(s.deaths,0)) AS deaths FROM plan_sessions s WHERE "
            + FILTER + " GROUP BY s.user_id) SELECT count(*),count(CASE WHEN joined>=? AND joined<? THEN 1 END),"
            + "count(CASE WHEN joined<? THEN 1 END),sum(visits),sum(duration),sum(afk),sum(kills),sum(deaths)"
            + " FROM players LEFT JOIN registrations USING(user_id)";
        long players, first, returning, sessions, play, afk, kills, deaths;
        try (var p = statement(c, sql, server, server, start, stop, now, start, stop, start); var r = p.executeQuery()) {
            r.next();
            players=r.getLong(1); first=r.getLong(2); returning=r.getLong(3); sessions=r.getLong(4);
            play=r.getLong(5); afk=r.getLong(6); kills=r.getLong(7); deaths=r.getLong(8);
        }
        long count = 0, tpsCount = 0, cpuCount = 0, ramCount = 0, low = 0, severe = 0;
        double tpsSum = 0, cpuSum = 0, ramSum = 0;
        int daysSampled = 0, daysLow = 0;
        Integer peak = null;
        for (long day = start; day < stop; day += DAY) {
            var m = perf.measures.get(day);
            if (m == null) continue;
            var t = m.telemetry;
            count += t.samples;
            if (t.measuredTps > 0) {
                daysSampled++; tpsCount += t.measuredTps; tpsSum += t.tps * t.measuredTps;
                low += t.lowTps; severe += t.severeTps;
                if (t.lowTps > 0) daysLow++;
            }
            if (m.cpuCount > 0) { cpuCount += m.cpuCount; cpuSum += t.cpu * m.cpuCount; }
            if (m.ramCount > 0) { ramCount += m.ramCount; ramSum += t.ramMiB * m.ramCount; }
            if (t.peakOnline != null) peak = peak == null ? t.peakOnline : Math.max(peak, t.peakOnline);
        }
        return new Totals(players, first, returning, players - first - returning, sessions, play, afk, kills, deaths,
            count, tpsCount, low, severe, daysSampled, daysLow, tpsCount == 0 ? null : tpsSum / tpsCount,
            cpuCount == 0 ? null : cpuSum / cpuCount, ramCount == 0 ? null : ramSum / ramCount, peak);
    }

    private static Cohort cohort(Connection c, int server, long start, long end, long now) throws SQLException {
        try (var p = statement(c, "WITH " + REGISTRATIONS + """
             SELECT count(*),sum(EXISTS(SELECT 1 FROM plan_sessions s WHERE s.server_id=?
                AND s.user_id=registrations.user_id AND s.session_start>=joined+86400000
                AND s.session_start<=joined+604800000 AND s.session_end>=s.session_start AND s.session_end<=?))
             FROM registrations WHERE joined>=? AND joined<?
             """, server, server, now, start, end); var r = p.executeQuery()) {
            r.next();
            return new Cohort(r.getLong(1), r.getLong(2));
        }
    }

    private static Modes modes(Connection c, int server, long start, long stop, long now) throws SQLException {
        try (var p = statement(c, """
            SELECT sum(max(w.survival_time,0)),sum(max(w.creative_time,0)),
                   sum(max(w.adventure_time,0)),sum(max(w.spectator_time,0))
            FROM plan_world_times w JOIN plan_sessions s
            ON s.id=w.session_id AND s.server_id=w.server_id AND s.user_id=w.user_id WHERE
            """ + " " + FILTER, server, start, stop, now); var r = p.executeQuery()) {
            r.next();
            return new Modes(r.getLong(1), r.getLong(2), r.getLong(3), r.getLong(4));
        }
    }

    private static List<HeatSlot> heatmap(Connection c, int server, long start, long stop, long now,
                                           Long coverageStart) throws SQLException {
        int[] occurrences = new int[7];
        if (coverageStart != null) {
            for (long day = Math.max(start, coverageStart); day < stop; day += DAY)
                occurrences[(int) Math.floorMod(day / DAY + 3, 7)]++;
        }
        long[][] starts = new long[7][6];
        // 1970-01-01 was Thursday. Each column is a four-hour UTC block.
        try (var p = statement(c, """
            SELECT (s.session_start/86400000+3)%7, (s.session_start/14400000)%6, count(*)
            FROM plan_sessions s WHERE
            """ + " " + FILTER + " GROUP BY 1,2", server, start, stop, now); var r = p.executeQuery()) {
            while (r.next()) starts[r.getInt(1)][r.getInt(2)] = r.getLong(3);
        }
        var slots = new ArrayList<HeatSlot>(42);
        for (int day = 0; day < 7; day++)
            for (int slot = 0; slot < 6; slot++)
                slots.add(new HeatSlot(day, slot * 4, occurrences[day], starts[day][slot]));
        return List.copyOf(slots);
    }
}
