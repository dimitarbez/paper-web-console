package dev.dimo.paperwebconsole.web;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.time.Clock;
import org.bukkit.Server;

final class ServerHealth {
    private final Server server;
    private final Clock clock;
    private final ServiceMemory serviceMemory;
    private volatile TickSample lastTickSample;

    ServerHealth(Server server, Clock clock) {
        this.server = server;
        this.clock = clock;
        this.serviceMemory = ServiceMemory.currentProcess();
    }

    // Run only on Paper's main thread. HTTP reads never wait on the tick loop.
    void sampleTicks() {
        double[] tps = server.getTPS();
        lastTickSample = new TickSample(clock.millis(), tps.length > 0 ? metric(tps[0]) : null,
            metric(server.getAverageTickTime()), server.getOnlinePlayers().size(), server.getMaxPlayers());
    }

    Snapshot snapshot() {
        long now = clock.millis();
        TickSample sample = lastTickSample;
        Long ageMillis = sample == null ? null : Math.max(0, now - sample.atEpochMillis());
        boolean stale = isStale(ageMillis);
        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        return new Snapshot(sample, ageMillis, stale, serviceMemory.read(), heap.getUsed(),
            heap.getMax() > 0 ? heap.getMax() : null, ManagementFactory.getRuntimeMXBean().getUptime());
    }

    HealthHistory.Point historyPoint() {
        long now = clock.millis();
        TickSample ticks = lastTickSample;
        Long age = ticks == null ? null : Math.max(0, now - ticks.atEpochMillis());
        ServiceMemory.Usage memory = serviceMemory.read();
        return new HealthHistory.Point(now, isStale(age) ? null : ticks.averageMspt(),
            memory == null ? null : memory.usedBytes(), memory == null ? null : memory.limitBytes());
    }

    private static boolean isStale(Long ageMillis) {
        return ageMillis == null || ageMillis >= 10_000;
    }

    private static Double metric(double value) {
        return Double.isFinite(value) && value >= 0 ? value : null;
    }

    record TickSample(long atEpochMillis, Double tps1m, Double averageMspt, int playersOnline, int playerLimit) {}
    record Snapshot(TickSample ticks, Long tickAgeMillis, boolean ticksStale, ServiceMemory.Usage serviceMemory,
                    long heapUsedBytes, Long heapMaxBytes, long uptimeMillis) {}
}
