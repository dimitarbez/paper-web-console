package dev.dimo.paperwebconsole.analytics;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.sql.*;
import java.time.*;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class PlanAnalyticsTest {
    static final long D=PlanAnalytics.DAY, now=100*D+D/2;
    static final String uuid=UUID.randomUUID().toString();
    @TempDir Path dir;
    Path file;
    Connection writer;
    @BeforeEach void init() throws Exception {
        file=dir.resolve("fixture.db");
        writer=DriverManager.getConnection("jdbc:sqlite:"+file); try(var s=writer.createStatement()){
            s.execute("PRAGMA journal_mode=WAL");
            s.execute("CREATE TABLE plan_servers(id INTEGER,uuid TEXT,is_proxy INTEGER,is_installed INTEGER)");
            s.execute("CREATE TABLE plan_sessions(id INTEGER,user_id INTEGER,server_id INTEGER,session_start INTEGER,session_end INTEGER,mob_kills INTEGER,deaths INTEGER,afk_time INTEGER)");
            s.execute("CREATE TABLE plan_user_info(user_id INTEGER,server_id INTEGER,registered INTEGER)");
            s.execute("CREATE TABLE plan_world_times(user_id INTEGER,server_id INTEGER,session_id INTEGER,survival_time INTEGER,creative_time INTEGER,adventure_time INTEGER,spectator_time INTEGER)");
            s.execute("CREATE TABLE plan_tps(server_id INTEGER,date INTEGER,tps REAL,cpu_usage REAL,ram_usage INTEGER,players_online INTEGER)");
            s.execute("INSERT INTO plan_servers VALUES(1,'"+uuid+"',0,1),(2,'another',0,1)");
        }
    }
    @AfterEach void close() throws Exception {writer.close();}
    void exec(String sql) throws SQLException {try(var s=writer.createStatement()){s.execute(sql);}}
    PlanAnalytics.Report read() throws Exception {try(var c=PlanAnalytics.readOnly(file)){return PlanAnalytics.query(c,uuid,now,7);}}
    @Test void isolatesServersExcludesOpenSessionsCapsAfkAndRetainsTelemetryGaps() throws Exception {
        long s=95*D;
        exec("INSERT INTO plan_user_info VALUES(1,1,"+(s-8*D)+"),(2,1,"+s+")");
        exec("INSERT INTO plan_sessions VALUES(1,1,1,"+s+","+(s+10000)+",3,1,600),(2,2,1,"+s+","+(s+5000)+",1,0,7000),(3,2,1,"+s+",0,1,0,0),(4,1,2,"+s+","+(s+9000)+",20,0,0)");
        exec("INSERT INTO plan_world_times VALUES(1,1,1,8800,1200,0,0),(1,2,4,9000,0,0,0)");
        exec("INSERT INTO plan_tps VALUES(1,"+s+",18,40,1100,2),(1,"+(s+2000)+",20,60,1300,3),(1,"+(s+2*D)+",20,-1,1500,1),(2,"+s+",4,90,6000,20)");
        var r=read();assertEquals(8,r.daily().size());assertEquals(93*D,r.start());
        assertEquals(2,r.totals().sessions());assertEquals(2,r.totals().uniquePlayers());
        assertEquals(1,r.totals().returning());assertEquals(1,r.totals().firstTime());assertEquals(15000,r.totals().playMs());
        assertEquals(5600,r.totals().afkMs());assertEquals(4,r.totals().kills());assertEquals(8800,r.modes().survival());
        assertNull(r.daily().get(3).performance());assertNull(r.daily().get(4).performance().cpu());
        assertEquals(50,r.totals().meanCpu());assertEquals(58/3.0,r.totals().meanTps(),.001);
        assertEquals(3,r.totals().peakOnline());assertEquals(3,r.totals().performanceSamples());
        assertEquals(0,r.totals().lowTps());assertEquals(2,r.totals().daysSampled());
        assertEquals(1,r.daily().get(2).visits().firstTime());assertEquals(1,r.daily().get(2).visits().returning());
    }
    @Test void separatesTodayAndComparesEqualFullWindows() throws Exception {
        long previous = 86 * D, current = 93 * D, today = 100 * D;
        exec("INSERT INTO plan_user_info VALUES(1,1,"+previous+"),(2,1,"+today+")");
        exec("INSERT INTO plan_sessions VALUES(1,1,1,"+previous+","+(previous+1000)+",0,0,0),"
            + "(2,1,1,"+current+","+(current+1000)+",0,0,0),(3,2,1,"+today+","+(today+1000)+",0,0,0)");
        exec("INSERT INTO plan_tps VALUES(1,"+previous+",20,28,1000,1),(1,"+current+",18,47,2000,3),"
            + "(1,"+(current+1000)+",17,47,2000,3),(1,"+(current+2000)+",9,47,2000,3),(1,"+today+",8,48,3000,4)");
        var r=read();
        assertEquals(1,r.daily().getLast().visits().firstTime());assertEquals(1,r.totals().uniquePlayers());
        assertEquals(1,r.comparison().prior().sessions());assertTrue(r.comparison().hasEarlierHistory());
        assertEquals(2,r.totals().lowTps());assertEquals(1,r.totals().severeTps());assertEquals(1,r.totals().daysLow());
        assertEquals(93*D,r.comparison().end());assertEquals(86*D,r.comparison().start());
        assertEquals(9,r.daily().getFirst().performance().lowestTps());assertEquals(8,r.daily().getLast().performance().lowestTps());
        assertEquals(42,r.heatmap().size());assertEquals(1,r.heatmap().stream().mapToLong(PlanAnalytics.HeatSlot::starts).sum());
        assertEquals(1,r.heatmap().stream().filter(h->h.starts()==1).findFirst().orElseThrow().occurrences());
    }
    @Test void retentionUsesMatureCohortAndDistinctReturns() throws Exception {
        long joined=90*D;
        exec("INSERT INTO plan_user_info VALUES(1,1,"+joined+"),(2,1,"+joined+"),(3,1,"+(98*D)+"),(1,2,"+joined+")");
        for(int offset:new int[]{1,2}){long t=joined+offset*D;exec("INSERT INTO plan_sessions VALUES("+offset+",1,1,"+t+","+(t+1000)+",0,0,0)");}
        exec("INSERT INTO plan_sessions VALUES(3,2,2,"+(joined+2*D)+","+(joined+2*D+1000)+",0,0,0)");
        assertEquals(new PlanAnalytics.Cohort(2,1),read().retention());
    }
    @Test void neverCreatesOrUpdatesPlanDataAndRejectsWrongServer() throws Exception {
        assertThrows(SQLException.class,()->PlanAnalytics.readOnly(dir.resolve("absent.db")));
        try(var c=PlanAnalytics.readOnly(file);var s=c.createStatement()){
            assertThrows(SQLException.class,()->s.executeUpdate("INSERT INTO plan_servers VALUES(3,'x',0,1)"));
            assertThrows(PlanAnalytics.Unavailable.class,()->PlanAnalytics.query(c,"missing",now,7));
        }
    }
    @Test void cachesByAllowedWindowAndReportsUnavailableWithoutLeakingErrors() throws Exception {
        AtomicInteger calls=new AtomicInteger();
        var clock=Clock.fixed(Instant.ofEpochMilli(now),ZoneOffset.UTC);
        try(var service=new PlanAnalytics(clock,()->{calls.incrementAndGet();throw new SQLException("private details");})){
            var one=service.report(7);assertSame(one,service.report(7));var r=one.get();
            assertFalse(r.available());assertFalse(r.message().contains("private"));service.report(30).get();assertEquals(2,calls.get());
            assertThrows(IllegalArgumentException.class,()->service.report(999));assertThrows(IllegalArgumentException.class,()->PlanAnalytics.days("-1"));
        }
    }
}
