package com.cfs.BMS.service;

import com.cfs.BMS.exception.SeatAlreadyBookedException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class InMemorySeatHoldService {

    private static final Duration HOLD_TTL = Duration.ofMinutes(5);

    private final Map<SeatKey, Hold> holds = new HashMap<>();
    private final Clock clock;

    public InMemorySeatHoldService() {
        this(Clock.systemUTC());
    }

    InMemorySeatHoldService(Clock clock) {
        this.clock = clock;
    }

    public synchronized Instant replaceHolds(Long showId, Long userId, Set<Long> seatIds) {
        Objects.requireNonNull(showId, "showId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(seatIds, "seatIds must not be null");
        Instant now = clock.instant();
        removeExpired(now);
        for (Long seatId : seatIds) {
            Objects.requireNonNull(seatId, "seatIds must not contain null");
            Hold current = holds.get(new SeatKey(showId, seatId));
            if (current != null && !current.userId().equals(userId)) {
                throw new SeatAlreadyBookedException("Seat with id " + seatId + " is temporarily held by another user");
            }
        }

        holds.entrySet().removeIf(entry ->
                entry.getKey().showId().equals(showId) && entry.getValue().userId().equals(userId));
        Instant expiresAt = now.plus(HOLD_TTL);
        for (Long seatId : seatIds) {
            holds.put(new SeatKey(showId, seatId), new Hold(userId, expiresAt));
        }
        return expiresAt;
    }

    public synchronized void requireHolds(Long showId, Long userId, Set<Long> seatIds) {
        Objects.requireNonNull(showId, "showId must not be null");
        Objects.requireNonNull(seatIds, "seatIds must not be null");
        removeExpired(clock.instant());
        for (Long seatId : seatIds) {
            Hold hold = holds.get(new SeatKey(showId, seatId));
            if (hold == null || !hold.userId().equals(userId)) {
                throw new SeatAlreadyBookedException("Your hold for seat " + seatId + " has expired or is no longer active");
            }
        }
    }

    public synchronized Set<Long> getHeldSeatIds(Long showId, Long userId) {
        if (showId == null) {
            return Set.of();
        }
        Instant now = clock.instant();
        removeExpired(now);
        Set<Long> seatIds = new HashSet<>();
        holds.forEach((key, hold) -> {
            if (key.showId().equals(showId) && !hold.userId().equals(userId)) {
                seatIds.add(key.seatId());
            }
        });
        return seatIds;
    }

    public synchronized void releaseHolds(Long showId, Long userId) {
        removeExpired(clock.instant());
        holds.entrySet().removeIf(entry ->
                entry.getKey().showId().equals(showId) && entry.getValue().userId().equals(userId));
    }

    public synchronized void releaseHolds(Long showId, Long userId, Set<Long> seatIds) {
        if (showId == null || userId == null || seatIds == null || seatIds.isEmpty()) {
            return;
        }
        removeExpired(clock.instant());
        for (Long seatId : seatIds) {
            if (seatId == null) {
                continue;
            }
            SeatKey key = new SeatKey(showId, seatId);
            Hold hold = holds.get(key);
            if (hold != null && hold.userId().equals(userId)) {
                holds.remove(key);
            }
        }
    }

    @Scheduled(fixedDelay = 60_000)
    public synchronized void removeExpiredHolds() {
        removeExpired(clock.instant());
    }

    private void removeExpired(Instant now) {
        holds.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
    }

    private record SeatKey(Long showId, Long seatId) { }

    private record Hold(Long userId, Instant expiresAt) { }
}
