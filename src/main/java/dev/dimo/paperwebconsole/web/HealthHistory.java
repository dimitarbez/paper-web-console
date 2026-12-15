package dev.dimo.paperwebconsole.web;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.List;

final class HealthHistory {
    static final long INTERVAL_MILLIS = 5_000L;
    static final long WINDOW_MILLIS = 30 * 60_000L;
    // Inclusive endpoints can represent 361 points at exact five-second intervals.
    private static final int MAX_POINTS = (int) (WINDOW_MILLIS / INTERVAL_MILLIS) + 1;

    private final Clock clock;
    private final ArrayDeque<Point> points = new ArrayDeque<>(MAX_POINTS);

    HealthHistory(Clock clock) {
        this.clock = clock;
    }

    synchronized void add(Point point) {
        Point last = points.peekLast();
        if (last != null && last.atEpochMillis() > point.atEpochMillis()) {
            // Old wall-clock timestamps cannot coexist with a new clock epoch.
            points.clear();
        } else if (last != null && last.atEpochMillis() == point.atEpochMillis()) {
            points.removeLast();
        }
        points.addLast(point);
        prune(point.atEpochMillis());
    }

    synchronized Window snapshot() {
        long now = clock.millis();
        if (!points.isEmpty() && points.peekLast().atEpochMillis() > now) {
            points.clear();
        }
        prune(now);
        return new Window(now, WINDOW_MILLIS, INTERVAL_MILLIS, List.copyOf(points));
    }

    private void prune(long now) {
        while (!points.isEmpty() && (points.size() > MAX_POINTS
                || points.peekFirst().atEpochMillis() < now - WINDOW_MILLIS)) {
            points.removeFirst();
        }
    }

    record Point(long atEpochMillis, Double tickMillis, Long serviceRamBytes, Long serviceLimitBytes) {}
    record Window(long nowEpochMillis, long windowMillis, long intervalMillis, List<Point> points) {}
}
