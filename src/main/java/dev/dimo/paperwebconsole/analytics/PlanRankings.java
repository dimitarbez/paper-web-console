package dev.dimo.paperwebconsole.analytics;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Bounded, local-server leaderboards. Only display names and aggregate scores leave SQLite. */
public final class PlanRankings {
    private static final int TOP_PLACES = 10;
    static final int MAX_ROWS_PER_BOARD = 20;
    private static final List<String> METRICS = List.of("active", "pvp", "mob", "visits", "deaths");

    private PlanRankings() {}

    public record Report(boolean available, String message, long generatedAt, int days, long start, long end,
                         int daysWithSessions, long completedSessions, List<Board> boards) {
        static Report unavailable(String message, long now, int days) {
            return new Report(false, message, now, days, 0, 0, 0, 0, List.of());
        }
    }

    public record Board(String metric, int scoredPlayers, int omittedAtCutoff, List<Rank> entries) {}
    public record Rank(int place, String name, long value, int tiedPlayers) {}

    static Report query(Connection c, String serverUuid, long now, int days) throws SQLException, PlanAnalytics.Unavailable {
        c.setAutoCommit(false);
        long end = Math.floorDiv(now, PlanAnalytics.DAY) * PlanAnalytics.DAY;
        long start = end - days * PlanAnalytics.DAY;
        int serverId;
        try (var q = c.prepareStatement("SELECT id FROM plan_servers WHERE uuid=? AND is_installed=1 AND is_proxy=0")) {
            q.setString(1, serverUuid);
            try (var row = q.executeQuery()) {
                if (!row.next()) throw new PlanAnalytics.Unavailable("No matching local Plan server history is available.");
                serverId = row.getInt(1);
            }
        }

        int sessionDays;
        long sessionCount;
        try (var q = c.prepareStatement("""
            SELECT count(DISTINCT session_start/86400000), count(*)
            FROM plan_sessions WHERE server_id=? AND session_start>=? AND session_start<?
              AND session_end>=session_start AND session_end<=?
            """)) {
            q.setInt(1, serverId); q.setLong(2, start); q.setLong(3, end); q.setLong(4, now);
            try (var row = q.executeQuery()) {
                row.next(); sessionDays = row.getInt(1); sessionCount = row.getLong(2);
            }
        }

        Map<String, List<Rank>> entries = new LinkedHashMap<>();
        Map<String, Integer> scored = new LinkedHashMap<>();
        Map<String, Integer> withinCutoff = new LinkedHashMap<>();
        // All time- and combat-bearing fields are scoped before aggregation, not filtered in the browser.
        // Group identity using UUID, never the current display name. PvP is independently timestamped.
        try (var q = c.prepareStatement("""
            WITH names AS (
                SELECT lower(uuid) AS id, max(nullif(trim(name),'')) AS label
                FROM plan_users WHERE uuid IS NOT NULL AND length(uuid)=36 GROUP BY lower(uuid)
            ), visits AS (
                SELECT lower(u.uuid) AS id,
                       sum(max(s.session_end-s.session_start-max(coalesce(s.afk_time,0),0),0))/1000 AS active,
                       sum(max(coalesce(s.mob_kills,0),0)) AS mob,
                       sum(max(coalesce(s.deaths,0),0)) AS deaths,
                       count(*) AS visits
                FROM plan_sessions s INNER JOIN plan_users u ON u.id=s.user_id
                WHERE s.server_id=? AND s.session_start>=? AND s.session_start<?
                    AND s.session_end>=s.session_start AND s.session_end<=?
                GROUP BY lower(u.uuid)
            ), pvp AS (
                SELECT lower(killer_uuid) AS id,count(*) AS kills
                FROM plan_kills
                WHERE server_uuid=? AND date>=? AND date<? AND lower(killer_uuid)<>lower(victim_uuid)
                GROUP BY lower(killer_uuid)
            ), scores AS (
                SELECT 'active' AS metric,id,active AS value FROM visits
                UNION ALL SELECT 'pvp',id,kills FROM pvp
                UNION ALL SELECT 'mob',id,mob FROM visits
                UNION ALL SELECT 'visits',id,visits FROM visits
                UNION ALL SELECT 'deaths',id,deaths FROM visits
            ), ranked AS (
                SELECT metric,scores.id,label,value,
                       rank() OVER (PARTITION BY metric ORDER BY value DESC) AS place,
                       count(*) OVER (PARTITION BY metric,value) AS tie_size,
                       count(*) OVER (PARTITION BY metric) AS total_scored,
                       row_number() OVER (PARTITION BY metric ORDER BY value DESC,label COLLATE NOCASE,scores.id) AS row_no
                FROM scores INNER JOIN names ON scores.id=names.id WHERE value>0
            ), leaders AS (
                SELECT *,count(*) OVER (PARTITION BY metric) AS cutoff_count
                FROM ranked WHERE place<=?
            )
            SELECT metric,label,value,place,tie_size,total_scored,cutoff_count FROM leaders WHERE row_no<=?
            ORDER BY metric,row_no
            """)) {
            q.setInt(1, serverId); q.setLong(2, start); q.setLong(3, end); q.setLong(4, now);
            q.setString(5, serverUuid); q.setLong(6, start); q.setLong(7, end);
            q.setInt(8, TOP_PLACES); q.setInt(9, MAX_ROWS_PER_BOARD);
            try (var rows = q.executeQuery()) {
                while (rows.next()) {
                    String metric = rows.getString(1);
                    entries.computeIfAbsent(metric, key -> new ArrayList<>())
                        .add(new Rank(rows.getInt(4), displayName(rows.getString(2)), rows.getLong(3), rows.getInt(5)));
                    scored.put(metric, rows.getInt(6));
                    withinCutoff.put(metric, rows.getInt(7));
                }
            }
        }
        c.rollback();
        List<Board> boards = METRICS.stream().map(metric -> {
            var leaders = entries.getOrDefault(metric, List.of());
            return new Board(metric, scored.getOrDefault(metric, 0),
                withinCutoff.getOrDefault(metric, 0) - leaders.size(), List.copyOf(leaders));
        }).toList();
        return new Report(true, "", now, days, start, end, sessionDays, sessionCount, boards);
    }

    static String displayName(String value) {
        if (value == null) return "Unnamed player";
        // Strip controls and bidi formatting, not legitimate punctuation or non-ASCII gamertags.
        String name = value.codePoints()
            .filter(cp -> !Character.isISOControl(cp) && Character.getType(cp) != Character.FORMAT)
            .limit(36).mapToObj(cp -> new String(Character.toChars(cp))).collect(Collectors.joining()).strip();
        return name.isEmpty() ? "Unnamed player" : name;
    }
}
