package com.cfs.BMS.service;


import com.cfs.BMS.dto.BookingRequest;
import com.cfs.BMS.entity.*;
import com.cfs.BMS.enums.BookingStatus;
import com.cfs.BMS.enums.SeatHoldStatus;
import com.cfs.BMS.event.ShowSeatAvailabilityChangedEvent;
import com.cfs.BMS.exception.ConflictException;
import com.cfs.BMS.exception.NotFoundException;
import com.cfs.BMS.exception.SeatAlreadyBookedException;
import com.cfs.BMS.repository.BookingRepository;
import com.cfs.BMS.repository.SeatRepository;
import com.cfs.BMS.repository.ShowSeatRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

@Service
@RequiredArgsConstructor
public class BookingService {

    private final BookingRepository bookingRepository;
    private final SeatRepository seatRepository;
    private final ShowSeatRepository showSeatRepository;
    private final UserService userService;
    private final ShowService showService;
    private final InMemorySeatHoldService seatHoldService;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * Concurrency-safe booking:
     * 1. Require active holds owned by the authenticated user.
     * 2. Idempotency short-circuit (safe retries).
     * 3. PESSIMISTIC_WRITE lock on show_seats rows for (showId, seatIds).
     * 4. Validate seat belongs to show's screen + status AVAILABLE.
     * 5. Mark BOOKED + persist Booking in same TX. Unique (show_id,seat_id)
     *    + idempotency_key guard rails at DB level.
     */
    @Transactional
    public Booking createBooking(BookingRequest request) {
        return createBooking(request, request.getUserId());
    }

    @Transactional
    public Booking createBooking(BookingRequest request, Long authenticatedUserId) {
        if (authenticatedUserId == null)
            throw new IllegalArgumentException("userId must not be null");
        request.setUserId(authenticatedUserId);
        Set<Long> seatIds = parseDistinctSeatIds(request.getSeatIds(), false);

        UUID key = request.getIdempotencyKey();
        if (key != null) {
            var existing = bookingRepository.findByIdempotencyKey(key);
            if (existing.isPresent()) {
                Booking booking = existing.get();
                if (!booking.getUser().getId().equals(authenticatedUserId)) {
                    throw new org.springframework.security.access.AccessDeniedException(
                            "You are not authorized to use this idempotency key");
                }
                return booking;
            }
        }

        seatHoldService.requireHolds(request.getShowId(), authenticatedUserId, seatIds);
        Booking booking = createBookingInternal(request, authenticatedUserId, List.copyOf(seatIds), key);
        Long showId = request.getShowId();
        runAfterCommit(() -> {
            seatHoldService.releaseHolds(showId, authenticatedUserId, seatIds);
            eventPublisher.publishEvent(new ShowSeatAvailabilityChangedEvent(showId));
        });
        return booking;
    }

    private Booking createBookingInternal(BookingRequest request, Long authenticatedUserId, List<Long> seatIds, UUID key) {
        User user = userService.getUserById(authenticatedUserId);
        Show show = showService.getShowById(request.getShowId());

        // Fast path: legacy bookings (pre-ShowSeat rows) — check confirmed seats.
        List<ShowSeat> locked = showSeatRepository.lockByShowIdAndSeatIds(show.getId(), seatIds);

        List<Seat> seats;
        if (locked.isEmpty()) {
            // No inventory rows (legacy data): fall back to booking_seats scan + validate.
            List<Long> taken = bookingRepository.findConfirmedSeatIdsByShowId(show.getId());
            for (Long sid : seatIds)
                if (taken.contains(sid)) throw new SeatAlreadyBookedException("Seat with id " + sid + " is already booked");
            seats = seatRepository.findAllById(seatIds);
            if (seats.size() != seatIds.size()) throw new NotFoundException("Some seats are invalid");
            validateSameScreen(show, seats);
            Booking booking = Booking.builder()
                    .user(user).show(show).seats(seats)
                    .totalPrice(calculateTotal(show, seats)).status(BookingStatus.CONFIRMED)
                    .idempotencyKey(key != null ? key : UUID.randomUUID())
                    .build();
            try {
                return bookingRepository.saveAndFlush(booking);
            } catch (DataIntegrityViolationException e) {
                throw new ConflictException("Booking conflict — retry with a new idempotency key");
            }
        }

        if (locked.size() != seatIds.size())
            throw new NotFoundException("Some seats are invalid for this show (missing inventory rows)");
        for (ShowSeat ss : locked) {
            if (ss.getStatus() != SeatHoldStatus.AVAILABLE)
                throw new SeatAlreadyBookedException("Seat with id " + ss.getSeat().getId() + " is already booked");
            if (!ss.getSeat().getScreen().getId().equals(show.getScreen().getId()))
                throw new IllegalArgumentException("Seat " + ss.getSeat().getId() + " does not belong to this show's screen");
        }
        locked.forEach(ss -> ss.setStatus(SeatHoldStatus.BOOKED));
        showSeatRepository.saveAll(locked);

        seats = locked.stream().map(ShowSeat::getSeat).toList();
        Booking booking = Booking.builder()
                .user(user).show(show).seats(new ArrayList<>(seats))
                .totalPrice(calculateTotal(show, seats)).status(BookingStatus.CONFIRMED)
                .idempotencyKey(key != null ? key : UUID.randomUUID())
                .build();
        try {
            return bookingRepository.saveAndFlush(booking);
        } catch (DataIntegrityViolationException e) {
            throw new SeatAlreadyBookedException("Seats were just booked by another request — please pick others");
        }
    }

    private BigDecimal calculateTotal(Show show, List<Seat> seats) {
        BigDecimal base = show.getTicketPrice() == null
                ? BigDecimal.ZERO : BigDecimal.valueOf(show.getTicketPrice());
        BigDecimal total = BigDecimal.ZERO;
        for (Seat seat : seats) {
            int surcharge = switch (seat.getSeatType()) {
                case PREMIUM -> 50;
                case VIP -> 100;
                case null, default -> 0;
            };
            total = total.add(base).add(BigDecimal.valueOf(surcharge));
        }
        return total;
    }

    private void validateSameScreen(Show show, List<Seat> seats) {
        Long screenId = show.getScreen().getId();
        for (Seat s : seats)
            if (s.getScreen() == null || !screenId.equals(s.getScreen().getId()))
                throw new IllegalArgumentException("Seat " + s.getId() + " does not belong to this show's screen");
    }

    @Transactional(readOnly = true)
    public Booking getBookingById(Long id) {
        Booking b = bookingRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("Booking not found with id: " + id));
        b.getSeats().size();
        return b;
    }

    public Page<Booking> getBookingByUser(Long userId, Pageable pageable) {
        return bookingRepository.findByUserId(userId, pageable);
    }

    /** Legacy non-paged variant. */
    public List<Booking> getBookingByUser(Long userId) {
        return getBookingByUser(userId, Pageable.unpaged()).getContent();
    }

    @Transactional
    public Booking cancelBooking(Long bookingId) {
        Booking booking = getBookingById(bookingId);
        if (booking.getStatus() == BookingStatus.CANCELLED) return booking;
        booking.setStatus(BookingStatus.CANCELLED);
        // Release inventory rows so seats become re-bookable.
        List<Long> seatIds = booking.getSeats().stream().map(Seat::getId).toList();
        if (!seatIds.isEmpty()) {
            var rows = showSeatRepository.lockByShowIdAndSeatIds(booking.getShow().getId(), seatIds);
            rows.forEach(r -> r.setStatus(SeatHoldStatus.AVAILABLE));
            showSeatRepository.saveAll(rows);
        }
        Booking saved = bookingRepository.save(booking);
        Long showId = booking.getShow().getId();
        runAfterCommit(() -> eventPublisher.publishEvent(new ShowSeatAvailabilityChangedEvent(showId)));
        return saved;
    }

    /** Back-compat alias (old typo). */
    @Transactional
    public Booking cancelbooking(Long bookingId) {
        return cancelBooking(bookingId);
    }

    @Transactional(readOnly = true)
    public List<Seat> getAvailableSeats(Long showId) {
        return getAvailableSeats(showId, null);
    }

    @Transactional(readOnly = true)
    public List<Seat> getAvailableSeats(Long showId, Long userId) {
        Show show = showService.getShowById(showId);
        List<Seat> allSeats = seatRepository.findByScreenId(show.getScreen().getId());
        Set<Long> blocked = getPersistentlyBlockedSeatIds(showId);
        blocked.addAll(seatHoldService.getHeldSeatIds(showId, userId));
        return allSeats.stream().filter(s -> !blocked.contains(s.getId())).toList();
    }

    @Transactional(readOnly = true)
    public List<Long> getPersistentlyAvailableSeatIds(Long showId) {
        Show show = showService.getShowById(showId);
        List<Seat> allSeats = seatRepository.findByScreenId(show.getScreen().getId());
        Set<Long> blocked = getPersistentlyBlockedSeatIds(showId);
        return allSeats.stream()
                .map(Seat::getId)
                .filter(id -> !blocked.contains(id))
                .toList();
    }

    private Set<Long> getPersistentlyBlockedSeatIds(Long showId) {
        Set<Long> blocked = new HashSet<>();
        // Prefer inventory table when populated.
        List<ShowSeat> rows = showSeatRepository.findByShowId(showId);
        if (!rows.isEmpty()) {
            rows.forEach(r -> {
                if (r.getStatus() != SeatHoldStatus.AVAILABLE) {
                    blocked.add(r.getSeat().getId());
                }
            });
        } else {
            blocked.addAll(bookingRepository.findConfirmedSeatIdsByShowId(showId));
        }
        return blocked;
    }

    @Transactional(readOnly = true)
    public java.time.Instant updateSeatHolds(Long showId, Long userId, List<Long> requestedSeatIds) {
        if (showId == null)
            throw new IllegalArgumentException("showId must not be null");
        if (userId == null)
            throw new IllegalArgumentException("userId must not be null");
        Set<Long> distinct = parseDistinctSeatIds(requestedSeatIds, true);
        if (distinct.size() > InMemorySeatHoldService.MAX_HELD_SEATS_PER_USER) {
            throw new IllegalArgumentException(
                    "You can hold up to " + InMemorySeatHoldService.MAX_HELD_SEATS_PER_USER + " seats at a time");
        }

        List<Seat> available = getAvailableSeats(showId, userId);
        Map<Long, Seat> availableById = new HashMap<>();
        available.forEach(seat -> availableById.put(seat.getId(), seat));
        for (Long seatId : distinct) {
            if (!availableById.containsKey(seatId)) {
                throw new SeatAlreadyBookedException("Seat with id " + seatId + " is not available");
            }
        }
        java.time.Instant expiresAt = seatHoldService.replaceHolds(showId, userId, distinct);
        eventPublisher.publishEvent(new ShowSeatAvailabilityChangedEvent(showId));
        return expiresAt;
    }

    private void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private Set<Long> parseDistinctSeatIds(List<Long> requestedSeatIds, boolean allowEmpty) {
        if (requestedSeatIds == null)
            throw new IllegalArgumentException("seatIds must not be null");
        if (!allowEmpty && requestedSeatIds.isEmpty())
            throw new IllegalArgumentException("seatIds must not be empty");
        Set<Long> distinct = new HashSet<>();
        for (Long seatId : requestedSeatIds) {
            if (seatId == null)
                throw new IllegalArgumentException("seatIds must not contain null");
            if (!distinct.add(seatId))
                throw new IllegalArgumentException("Duplicate seatIds in request");
        }
        return distinct;
    }
}
