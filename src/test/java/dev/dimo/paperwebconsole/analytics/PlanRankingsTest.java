package dev.dimo.paperwebconsole.analytics;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanRankingsTest {
    private static final String SERVER = "b912d109-f433-4748-b64d-396d62deab4d";
    private static final String OTHER = "f6d28bc0-523e-4c84-97d9-b5d1fd688acf";
    private static final long DAY = PlanAnalytics.DAY;
    private static final long TODAY = 200 * DAY;
    private static final long NOW = TODAY + DAY/2;
    private static final long START = TODAY - 7*DAY;
    @TempDir Path temp;
    private Path db;
    private Connection writer;

    @BeforeEach void setup() throws Exception {
        db = temp.resolve("fixture.db");
        writer = DriverManager.getConnection("jdbc:sqlite:"+db);
        sql("PRAGMA journal_mode=WAL");
        sql("CREATE TABLE plan_servers(id INTEGER, uuid TEXT, is_installed INTEGER, is_proxy INTEGER)");
        sql("CREATE TABLE plan_users(id INTEGER, uuid TEXT, name TEXT)");
        sql("CREATE TABLE plan_sessions(id INTEGER PRIMARY KEY, user_id INTEGER, server_id INTEGER, session_start INTEGER, session_end INTEGER, afk_time INTEGER, mob_kills INTEGER, deaths INTEGER)");
        sql("CREATE TABLE plan_kills(killer_uuid TEXT, victim_uuid TEXT, server_uuid TEXT, date INTEGER)");
        sql("INSERT INTO plan_servers VALUES (1,'"+SERVER+"',1,0),(2,'"+OTHER+"',1,0)");
    }

    @AfterEach void close() throws Exception { writer.close(); }

    private void sql(String query) throws SQLException {
        try (var s = writer.createStatement()) { s.execute(query); }
    }

    private static String player(int id) { return String.format("c90694ec-5daa-4481-9110-%012d",id); }

    private void user(int id, String name) throws SQLException {
        try (var q=writer.prepareStatement("INSERT INTO plan_users VALUES(?,?,?)")) {
            q.setInt(1,id);q.setString(2,player(id));q.setString(3,name);q.executeUpdate();
        }
    }

    private void session(int user,int server,long start,long end,long afk,int mobs,int deaths) throws SQLException {
        sql("INSERT INTO plan_sessions(user_id,server_id,session_start,session_end,afk_time,mob_kills,deaths)"
            +" VALUES("+user+","+server+","+start+","+end+","+afk+","+mobs+","+deaths+")");
    }

    private void pvp(int killer,int victim,String server,long start) throws SQLException {
        sql("INSERT INTO plan_kills VALUES ('"+player(killer)+"','"+player(victim)+"','"+server+"',"+start+")");
    }

    private PlanRankings.Report read() throws Exception {
        try (var c=PlanAnalytics.readOnly(db)) { return PlanRankings.query(c,SERVER,NOW,7); }
    }

    private static PlanRankings.Board board(PlanRankings.Report r,String key) {
        return r.boards().stream().filter(b->b.metric().equals(key)).findFirst().orElseThrow();
    }

    @Test void localWindowsAreReadOnlyAndPvpIsNotMobKills() throws Exception {
        for(int i=1;i<=3;i++) user(i,"Player"+i);
        session(1,1,START,START+9_999,4_000,8,2); // 5 full active seconds; day boundary included.
        session(2,1,START+DAY,START+DAY+5_999,0,7,3);
        session(3,1,START+DAY,START+DAY+100_000,1_000_000,0,0); // Bad AFK cannot make negative active time.
        session(1,1,TODAY,TODAY+100_000,0,999,99); // Partial today excluded.
        session(2,1,START-1,START+99_999,0,999,99); // Session starts before chosen range.
        session(2,1,START,0,0,999,99); // Open or corrupt.
        session(1,2,START,START+100_000,0,999,99); // Different server.
        pvp(2,1,SERVER,START); pvp(2,3,SERVER,START+1);
        pvp(2,2,SERVER,START+2); pvp(1,2,OTHER,START+3);
        pvp(1,2,SERVER,TODAY);
        var r=read();
        assertEquals(3,r.completedSessions());assertEquals(2,r.daysWithSessions());
        assertEquals(START,r.start());assertEquals(TODAY,r.end());
        assertEquals(2,board(r,"active").entries().size());
        assertEquals(new PlanRankings.Rank(1,"Player1",5,2),board(r,"active").entries().getFirst());
        assertEquals(new PlanRankings.Rank(1,"Player2",5,2),board(r,"active").entries().getLast());
        assertEquals(new PlanRankings.Rank(1,"Player2",2,1),board(r,"pvp").entries().getFirst());
        assertEquals(1,board(r,"pvp").scoredPlayers());
        assertEquals(new PlanRankings.Rank(1,"Player1",8,1),board(r,"mob").entries().getFirst());
        assertEquals(new PlanRankings.Rank(1,"Player2",3,1),board(r,"deaths").entries().getFirst());
        assertEquals(3,board(r,"visits").scoredPlayers());
        try(var c=PlanAnalytics.readOnly(db);var stmt=c.createStatement()){
            assertThrows(SQLException.class,()->stmt.execute("DELETE FROM plan_kills"));
        }
    }

    @Test void competitionRankingKeepsTiesAcrossCutoffWithoutUnboundedRows() throws Exception {
        for(int i=1;i<=26;i++){
            user(i,"Player"+String.format("%02d",i));
            session(i,1,START,START+1000,0,i==1?12:i<26?8:1,0);
        }
        var mob=board(read(),"mob");
        assertEquals(26,mob.scoredPlayers());assertEquals(5,mob.omittedAtCutoff());
        assertEquals(20,mob.entries().size());
        assertEquals(1,mob.entries().getFirst().place());
        assertEquals(2,mob.entries().getLast().place());
        assertEquals(24,mob.entries().getLast().tiedPlayers());
    }

    @Test void returnsEmptyBoardsAndSanitizesDisplayNames() throws Exception {
        var r=read();
        assertTrue(r.available());assertEquals(0,r.completedSessions());assertEquals(5,r.boards().size());
        assertTrue(r.boards().stream().allMatch(b->b.entries().isEmpty()));
        assertEquals("Green Observer",PlanRankings.displayName(" Green \u202EObserver\r\n"));
        assertEquals("Unnamed player",PlanRankings.displayName(null));
        assertEquals("Unnamed player",PlanRankings.displayName("\t\u2066"));
    }

    @Test void cachesByAllowedRangeAndDoesNotRevealSqlErrors() throws Exception {
        var calls=new AtomicInteger();
        try(var service=new PlanAnalytics(Clock.fixed(Instant.ofEpochMilli(NOW),ZoneOffset.UTC),
                ()->{calls.incrementAndGet();throw new SQLException("not for browsers");})){
            var request=service.rankings(7);
            assertSame(request,service.rankings(7));
            assertFalse(request.get().available());assertFalse(request.get().message().contains("not for browsers"));
            assertThrows(IllegalArgumentException.class,()->service.rankings(14));
            service.rankings(90).get();assertEquals(2,calls.get());
        }
    }
}
