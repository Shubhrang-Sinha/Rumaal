package com.cfs.BMS.service;

import com.cfs.BMS.exception.SeatAlreadyBookedException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class InMemorySeatHoldServiceTest {

    @Test
    void holdIsExclusiveAndExpiresAfterFiveMinutes() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        InMemorySeatHoldService holds = new InMemorySeatHoldService(clock);

        assertEquals(clock.instant().plusSeconds(300), holds.replaceHolds(1L, 10L, Set.of(20L)));
        assertEquals(Set.of(20L), holds.getHeldSeatIds(1L, 11L));
        assertTrue(holds.getHeldSeatIds(1L, 10L).isEmpty());
        assertThrows(SeatAlreadyBookedException.class, () -> holds.replaceHolds(1L, 11L, Set.of(20L)));

        clock.advanceSeconds(300);
        assertTrue(holds.getHeldSeatIds(1L, 11L).isEmpty());
        assertDoesNotThrow(() -> holds.replaceHolds(1L, 11L, Set.of(20L)));
    }

    @Test
    void replacementDoesNotDiscardExistingHoldsWhenRequestedSeatIsTaken() {
        InMemorySeatHoldService holds = new InMemorySeatHoldService(
                new MutableClock(Instant.parse("2026-01-01T00:00:00Z")));
        holds.replaceHolds(1L, 10L, Set.of(20L));
        holds.replaceHolds(1L, 11L, Set.of(21L));

        assertThrows(SeatAlreadyBookedException.class,
                () -> holds.replaceHolds(1L, 10L, Set.of(21L)));
        assertEquals(Set.of(20L), holds.getHeldSeatIds(1L, 11L));
        assertEquals(Set.of(21L), holds.getHeldSeatIds(1L, 10L));
    }

    @Test
    void selectiveReleaseAndPerShowIsolationPreserveOtherHolds() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        InMemorySeatHoldService holds = new InMemorySeatHoldService(clock);

        holds.replaceHolds(1L, 10L, Set.of(20L, 21L));
        holds.replaceHolds(2L, 10L, Set.of(30L));

        holds.releaseHolds(1L, 10L, Set.of(20L));
        assertEquals(Set.of(21L), holds.getHeldSeatIds(1L, 11L));
        assertEquals(Set.of(30L), holds.getHeldSeatIds(2L, 11L));

        assertThrows(SeatAlreadyBookedException.class, () -> holds.requireHolds(1L, 10L, Set.of(20L)));
        assertDoesNotThrow(() -> holds.requireHolds(1L, 10L, Set.of(21L)));

        holds.replaceHolds(1L, 10L, Set.of());
        assertTrue(holds.getHeldSeatIds(1L, 11L).isEmpty());
        assertEquals(Set.of(30L), holds.getHeldSeatIds(2L, 11L));
    }

    @Test
    void enforcesMaxTenHeldSeatsPerUserAcrossShows() {
        InMemorySeatHoldService holds = new InMemorySeatHoldService(
                new MutableClock(Instant.parse("2026-01-01T00:00:00Z")));

        Set<Long> tenSeats = Set.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L);
        assertDoesNotThrow(() -> holds.replaceHolds(1L, 10L, tenSeats));
        assertEquals(tenSeats, holds.getUserHeldSeatIds(1L, 10L));

        Set<Long> elevenSeats = Set.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L, 11L);
        assertThrows(IllegalArgumentException.class, () -> holds.replaceHolds(1L, 10L, elevenSeats));

        holds.replaceHolds(1L, 10L, Set.of(1L, 2L, 3L, 4L, 5L, 6L));
        assertDoesNotThrow(() -> holds.replaceHolds(2L, 10L, Set.of(21L, 22L, 23L, 24L)));
        assertThrows(IllegalArgumentException.class,
                () -> holds.replaceHolds(2L, 10L, Set.of(21L, 22L, 23L, 24L, 25L)));
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant current) {
            this.current = current;
        }

        private void advanceSeconds(long seconds) {
            current = current.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
