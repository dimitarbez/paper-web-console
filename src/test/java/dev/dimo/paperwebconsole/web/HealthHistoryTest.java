package dev.dimo.paperwebconsole.web;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

final class HealthHistoryTest {
    private final TestClock clock = new TestClock();
    private final HealthHistory history = new HealthHistory(clock);

    @Test void startsEmptyAndKeepsMissingMetricsMissing() {
        assertTrue(history.snapshot().points().isEmpty());
        history.add(point(null));
        var sample = history.snapshot().points().getFirst();
        assertNull(sample.tickMillis());
        assertNull(sample.serviceRamBytes());
    }

    @Test void retainsOnlyThirtyMinutesEvenWithoutReaders() {
        for (int i = 0; i <= 1000; i++) {
            clock.ms = i * 5000L;
            history.add(point(1.2));
        }
        var points = history.snapshot().points();
        assertEquals(361, points.size());
        assertEquals(clock.ms - 1_800_000L, points.getFirst().atEpochMillis());
        assertEquals(clock.ms, points.getLast().atEpochMillis());
        clock.ms += 1_800_001L;
        assertTrue(history.snapshot().points().isEmpty());
    }

    @Test void sizeRemainsBoundedEvenWithSamplesTooCloseTogether() {
        for (int i = 0; i < 500; i++) {
            clock.ms = i;
            history.add(point(1.2));
        }
        assertEquals(361, history.snapshot().points().size());
    }

    @Test void replacesDuplicateTimestampAndResetsOnBackwardClockJump() {
        clock.ms = 10000L;
        history.add(point(2.0));
        history.add(point(3.0));
        assertEquals(3.0, history.snapshot().points().getFirst().tickMillis());
        assertEquals(1, history.snapshot().points().size());
        clock.ms = 9000L;
        history.add(point(4.0));
        assertEquals(1, history.snapshot().points().size());
        assertEquals(4.0, history.snapshot().points().getFirst().tickMillis());
    }

    @Test void snapshotsAreImmutableAndIndependent() {
        history.add(point(5.0));
        var before = history.snapshot();
        assertThrows(UnsupportedOperationException.class, () -> before.points().clear());
        clock.ms += 5000;
        history.add(point(10.0));
        assertEquals(1, before.points().size());
        assertEquals(2, history.snapshot().points().size());
    }

    private HealthHistory.Point point(Double milliseconds) {
        return new HealthHistory.Point(clock.ms, milliseconds, null, null);
    }

    private static final class TestClock extends Clock {
        long ms;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(ms); }
        @Override public long millis() { return ms; }
    }
}
