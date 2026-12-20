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
    private final Map<Integer,Cached> cache = new HashMap<>();
    record Cached(long expires, CompletableFuture<Report> report) {}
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
        Cached old = cache.get(days);
        if (old != null && (!old.report.isDone() || old.expires > now)) return old.report;
        var future = CompletableFuture.supplyAsync(() -> {
            try {
                Database db = source.open();
                try (Connection c = db.connection()) { return query(c, db.uuid(), now, days); }
            } catch (Unavailable ex) { return Report.unavailable(ex.getMessage(), now, days); }
            catch (Exception | LinkageError ex) { return Report.unavailable("Plan history could not be read. Check the installed Plan version, database and server identity.", now, days); }
        }, worker);
        cache.put(days, new Cached(Math.min(now + 60_000, (Math.floorDiv(now,DAY)+1)*DAY),future));
        return future;
    }
    @Override public synchronized void close() { cache.clear(); worker.shutdownNow(); }
    static class Unavailable extends Exception { Unavailable(String reason) { super(reason); } }
    public record Report(boolean available, String message, long generatedAt, int days, long start, String zone,
                         List<Day> daily, Totals totals, Cohort retention, Modes modes, List<Hour> hours) {
        static Report unavailable(String message,long now,int days) { return new Report(false,message,now,days,0,"UTC",List.of(),null,null,null,List.of()); }
    }
    public record Visits(long players,long sessions,long playMs,long afkMs,long kills,long deaths) {}
    public record Telemetry(long samples, Double tps, Double cpu, Double ramMiB, Integer peakOnline) {}
    public record Day(long date, Visits visits, Telemetry performance) {}
    public record Totals(long uniquePlayers,long firstTime,long returning,long unknown,long sessions,long playMs,long afkMs,
                         long kills,long deaths,long performanceSamples,Double meanTps,Double meanCpu,Double meanRam,Integer peakOnline) {}
    public record Cohort(long eligible,long returned) {}
    public record Modes(long survival,long creative,long adventure,long spectator) {}
    public record Hour(int hour,long starts) {}
    private static PreparedStatement statement(Connection c,String sql,Object... params) throws SQLException {
        var p = c.prepareStatement(sql); try {
            for(int i=0;i<params.length;i++) p.setObject(i+1,params[i]);
            return p;
        } catch(SQLException e) {p.close();throw e;}
    }
    // Closed sessions assigned to their UTC start date. Ignore corrupt/open rows rather than estimating durations.
    private static final String FILTER = "s.server_id=? AND s.session_start>=? AND s.session_start<=? AND s.session_end>=s.session_start AND s.session_end<=?";
    private static final String DUR = "s.session_end-s.session_start";
    private static final String AFK = "min(max(coalesce(s.afk_time,0),0),s.session_end-s.session_start)";
    private static Double decimal(ResultSet r,int i) throws SQLException { double v=r.getDouble(i); return r.wasNull()?null:v; }
    private static Integer integer(ResultSet r,int i) throws SQLException { int v=r.getInt(i); return r.wasNull()?null:v; }
    static Report query(Connection c,String uuid,long now,int days) throws SQLException,Unavailable {
        // One SQLite snapshot across all queries, including WAL-backed current data.
        c.setAutoCommit(false);
        long start = (Math.floorDiv(now,DAY)-days+1)*DAY;
        int server;
        try(var p=statement(c,"SELECT id FROM plan_servers WHERE uuid=? AND is_proxy=0 AND is_installed=1",uuid); var r=p.executeQuery()) {
            if(!r.next()) throw new Unavailable("No matching local Plan server history is available."); server=r.getInt(1);
        }
        var byDay=new HashMap<Long,Visits>(); var perf=new HashMap<Long,Telemetry>();
        Object[] args={server,start,now,now};
        try(var p=statement(c,"SELECT (s.session_start/86400000)*86400000, count(DISTINCT s.user_id),count(*),sum("+DUR+"),sum("+AFK+"),sum(max(s.mob_kills,0)),sum(max(s.deaths,0)) FROM plan_sessions s WHERE "+FILTER+" GROUP BY 1",args); var r=p.executeQuery()) {
            while(r.next()) byDay.put(r.getLong(1),new Visits(r.getLong(2),r.getLong(3),r.getLong(4),r.getLong(5),r.getLong(6),r.getLong(7)));
        }
        long unique=0,first=0,returning=0;
        try(var p=statement(c,"WITH visitors AS (SELECT DISTINCT s.user_id FROM plan_sessions s WHERE "+FILTER+"), registrations AS (SELECT user_id, MIN(registered) AS first_seen FROM plan_user_info WHERE server_id=? AND registered>0 GROUP BY user_id) SELECT count(*),sum(CASE WHEN first_seen BETWEEN ? AND ? THEN 1 ELSE 0 END),sum(CASE WHEN first_seen<? THEN 1 ELSE 0 END) FROM visitors LEFT JOIN registrations USING(user_id)",server,start,now,now,server,start,now,start); var r=p.executeQuery()) {
            if(r.next()){unique=r.getLong(1);first=r.getLong(2);returning=r.getLong(3);}
        }
        Cohort cohort;
        try(var p=statement(c,"WITH cohort AS (SELECT user_id,min(registered) AS joined FROM plan_user_info WHERE server_id=? AND registered>0 GROUP BY user_id HAVING joined BETWEEN ? AND ?) SELECT count(*),sum(EXISTS(SELECT 1 FROM plan_sessions s WHERE s.server_id=? AND s.user_id=cohort.user_id AND s.session_start>=joined+86400000 AND s.session_start<=joined+604800000 AND s.session_end>=s.session_start AND s.session_end<=?)) FROM cohort",server,start-7*DAY,now-7*DAY,server,now);var r=p.executeQuery()){
            r.next();cohort=new Cohort(r.getLong(1),r.getLong(2));
        }
        var hours=new ArrayList<Hour>();
        try(var p=statement(c,"SELECT (s.session_start/3600000)%24,count(*) FROM plan_sessions s WHERE "+FILTER+" GROUP BY 1 ORDER BY 1",args); var r=p.executeQuery()){
            while(r.next()) hours.add(new Hour(r.getInt(1),r.getLong(2)));
        }
        Modes modes;
        try(var p=statement(c,"SELECT sum(max(w.survival_time,0)),sum(max(w.creative_time,0)),sum(max(w.adventure_time,0)),sum(max(w.spectator_time,0)) FROM plan_world_times w JOIN plan_sessions s ON s.id=w.session_id AND s.server_id=w.server_id AND s.user_id=w.user_id WHERE "+FILTER,args);var r=p.executeQuery()){
            r.next(); modes=new Modes(r.getLong(1),r.getLong(2),r.getLong(3),r.getLong(4));
        }
        long pc=0,nt=0,nc=0,nr=0;double st=0,sc=0,sr=0;Integer peak=null;
        try(var p=statement(c,"SELECT (date/86400000)*86400000,count(*),avg(CASE WHEN tps BETWEEN 0 AND 20 THEN tps END),avg(CASE WHEN cpu_usage BETWEEN 0 AND 100 THEN cpu_usage END),avg(CASE WHEN ram_usage>=0 THEN ram_usage END),max(CASE WHEN players_online>=0 THEN players_online END),count(CASE WHEN tps BETWEEN 0 AND 20 THEN 1 END),count(CASE WHEN cpu_usage BETWEEN 0 AND 100 THEN 1 END),count(CASE WHEN ram_usage>=0 THEN 1 END) FROM plan_tps WHERE server_id=? AND date BETWEEN ? AND ? GROUP BY 1",server,start,now);var r=p.executeQuery()){
            while(r.next()){
                var t=new Telemetry(r.getLong(2),decimal(r,3),decimal(r,4),decimal(r,5),integer(r,6));perf.put(r.getLong(1),t);pc+=t.samples;
                if(t.tps!=null){nt+=r.getLong(7);st+=t.tps*r.getLong(7);}
                if(t.cpu!=null){nc+=r.getLong(8);sc+=t.cpu*r.getLong(8);}
                if(t.ramMiB!=null){nr+=r.getLong(9);sr+=t.ramMiB*r.getLong(9);}
                if(t.peakOnline!=null)peak=peak==null?t.peakOnline:Math.max(peak,t.peakOnline);
            }
        }
        var daily=new ArrayList<Day>(days); long sessions=0,time=0,afk=0,kills=0,deaths=0;
        for(int i=0;i<days;i++){
            long date=start+DAY*i;var v=byDay.getOrDefault(date,new Visits(0,0,0,0,0,0));daily.add(new Day(date,v,perf.get(date)));
            sessions+=v.sessions;time+=v.playMs;afk+=v.afkMs;kills+=v.kills;deaths+=v.deaths;
        }
        c.rollback();
        return new Report(true,"",now,days,start,"UTC",List.copyOf(daily),
            new Totals(unique,first,returning,unique-first-returning,sessions,time,afk,kills,deaths,pc,nt==0?null:st/nt,nc==0?null:sc/nc,nr==0?null:sr/nr,peak),
            cohort,modes,List.copyOf(hours));
    }
}
