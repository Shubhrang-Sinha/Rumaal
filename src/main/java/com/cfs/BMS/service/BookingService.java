package com.cfs.BMS.service;


import com.cfs.BMS.dto.BookingRequest;
import com.cfs.BMS.entity.*;
import com.cfs.BMS.enums.BookingStatus;
import com.cfs.BMS.enums.SeatHoldStatus;
import com.cfs.BMS.exception.NotFoundException;
import com.cfs.BMS.exception.SeatAlreadyBookedException;
import com.cfs.BMS.repository.BookingRepository;
import com.cfs.BMS.repository.SeatRepository;
import com.cfs.BMS.repository.ShowRepository;
import com.cfs.BMS.repository.ShowSeatRepository;
import com.cfs.BMS.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

@Service
@RequiredArgsConstructor
public class BookingService {

    public static final int MAX_HELD_SEATS_PER_USER = 10;
    private static final Duration HOLD_TTL = Duration.ofMinutes(5);

    private final BookingRepository bookingRepository;
    private final SeatRepository seatRepository;
    private final ShowSeatRepository showSeatRepository;
    private final UserRepository userRepository;
    private final ShowRepository showRepository;
    private final ShowService showService;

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
        User user = lockUser(authenticatedUserId);

        UUID key = request.getIdempotencyKey();
        if (key != null) {
            var existing = bookingRepository.findByIdempotencyKey(key);
            if (existing.isPresent()) {
                Booking booking = existing.get();
                if (!booking.getUser().getId().equals(authenticatedUserId)) {
                    throw new org.springframework.security.access.AccessDeniedException(
                            "You are not authorized to use this idempotency key");
                }
                booking.getSeats().size();
                return booking;
            }
        }

        Show show = lockShow(request.getShowId());
        List<ShowSeat> locked = showSeatRepository.lockByShowIdAndSeatIds(show.getId(), List.copyOf(seatIds));
        if (locked.size() != seatIds.size()) {
            throw new SeatAlreadyBookedException("Some of your seat holds are no longer active");
        }

        Instant now = Instant.now();
        Set<Long> bookedIds = new HashSet<>(bookingRepository.findConfirmedSeatIdsByShowId(show.getId()));
        for (ShowSeat row : locked) {
            Long seatId = row.getSeat().getId();
            if (bookedIds.contains(seatId) || !row.isHeldAt(now) || !authenticatedUserId.equals(row.getHeldByUserId())) {
                throw new SeatAlreadyBookedException("Your hold for seat " + seatId + " is no longer active");
            }
        }

        List<Seat> seats = locked.stream().map(ShowSeat::getSeat).toList();
        locked.forEach(row -> row.clearHold(SeatHoldStatus.BOOKED));
        Booking booking = Booking.builder()
                .user(user).show(show).seats(new ArrayList<>(seats))
                .totalPrice(calculateTotal(show, seats)).status(BookingStatus.CONFIRMED)
                .idempotencyKey(key != null ? key : UUID.randomUUID())
                .build();
        try {
            return bookingRepository.saveAndFlush(booking);
        } catch (DataIntegrityViolationException e) {
            throw new SeatAlreadyBookedException("Booking conflict. Refresh your seats and try again.");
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
        Booking booking = bookingRepository.lockById(bookingId)
                .orElseThrow(() -> new NotFoundException("Booking not found with id: " + bookingId));
        if (booking.getStatus() == BookingStatus.CANCELLED) return booking;

        Long showId = booking.getShow().getId();
        lockShow(showId);
        booking.setStatus(BookingStatus.CANCELLED);
        List<Long> seatIds = booking.getSeats().stream().map(Seat::getId).toList();
        if (!seatIds.isEmpty()) {
            showSeatRepository.lockByShowIdAndSeatIds(showId, seatIds).stream()
                    .filter(row -> row.getStatus() == SeatHoldStatus.BOOKED)
                    .forEach(row -> row.clearHold(SeatHoldStatus.AVAILABLE));
        }
        return booking;
    }

    /** Back-compat alias (old typo). */
    @Transactional
    public Booking cancelbooking(Long bookingId) {
        return cancelBooking(bookingId);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Seat> getAvailableSeats(Long showId) {
        return getAvailableSeats(showId, null);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Seat> getAvailableSeats(Long showId, Long userId) {
        return getSeatAvailability(showId).availableSeats(userId);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SeatAvailability getSeatAvailability(Long showId) {
        Show show = showService.getShowById(showId);
        List<Seat> seats = seatRepository.findByScreenId(show.getScreen().getId());
        Set<Long> booked = new HashSet<>(bookingRepository.findConfirmedSeatIdsByShowId(showId));
        Map<Long, Long> holdOwners = new HashMap<>();
        List<ShowSeat> inventory = showSeatRepository.findByShowId(showId);
        Instant now = Instant.now();
        for (ShowSeat row : inventory) {
            Long seatId = row.getSeat().getId();
            if (row.getStatus() == SeatHoldStatus.BOOKED) {
                booked.add(seatId);
            } else if (row.isHeldAt(now)) {
                holdOwners.put(seatId, row.getHeldByUserId());
            }
        }
        return new SeatAvailability(seats.stream().filter(seat -> !booked.contains(seat.getId())).toList(),
                Map.copyOf(holdOwners));
    }

    public record SeatAvailability(List<Seat> unbookedSeats, Map<Long, Long> holdOwners) {
        public List<Seat> availableSeats(Long userId) {
            return unbookedSeats.stream()
                    .filter(seat -> !holdOwners.containsKey(seat.getId())
                            || holdOwners.get(seat.getId()).equals(userId))
                    .toList();
        }

        public List<Long> heldSeatIds(Long userId) {
            return unbookedSeats.stream().map(Seat::getId)
                    .filter(id -> userId != null && userId.equals(holdOwners.get(id)))
                    .toList();
        }
    }

    @Transactional
    public Instant updateSeatHolds(Long showId, Long userId, List<Long> requestedSeatIds) {
        if (showId == null)
            throw new IllegalArgumentException("showId must not be null");
        if (userId == null)
            throw new IllegalArgumentException("userId must not be null");
        Set<Long> distinct = parseDistinctSeatIds(requestedSeatIds, true);
        if (distinct.size() > MAX_HELD_SEATS_PER_USER) {
            throw new IllegalArgumentException("You can hold up to " + MAX_HELD_SEATS_PER_USER + " seats at a time");
        }

        // Always lock the user before the show to enforce the cap across concurrent requests.
        lockUser(userId);
        Show show = lockShow(showId);
        Instant now = Instant.now();
        if (!distinct.isEmpty()
                && showSeatRepository.countActiveHoldsOnOtherShows(userId, showId, now) + distinct.size()
                        > MAX_HELD_SEATS_PER_USER) {
            throw new IllegalArgumentException("You can hold up to " + MAX_HELD_SEATS_PER_USER + " seats at a time");
        }

        // The show lock also protects lazy creation of inventory rows for existing shows.
        Map<Long, ShowSeat> inventory = new HashMap<>();
        for (ShowSeat row : showSeatRepository.findByShowId(showId)) {
            Long seatId = row.getSeat().getId();
            inventory.put(seatId, row);
            if (row.getStatus() == SeatHoldStatus.HOLD
                    && userId.equals(row.getHeldByUserId()) && !distinct.contains(seatId)) {
                row.clearHold(SeatHoldStatus.AVAILABLE);
            }
        }
        Instant expiresAt = now.plus(HOLD_TTL);
        if (distinct.isEmpty()) {
            return expiresAt;
        }

        Map<Long, Seat> requestedSeats = new HashMap<>();
        seatRepository.findAllById(distinct).forEach(seat -> requestedSeats.put(seat.getId(), seat));
        Set<Long> bookedIds = new HashSet<>(bookingRepository.findConfirmedSeatIdsByShowId(showId));
        for (Long seatId : distinct) {
            Seat seat = requestedSeats.get(seatId);
            ShowSeat row = inventory.get(seatId);
            boolean blocked = row != null && (row.getStatus() == SeatHoldStatus.BOOKED
                    || (row.isHeldAt(now) && !userId.equals(row.getHeldByUserId())));
            if (seat == null || !show.getScreen().getId().equals(seat.getScreen().getId())
                    || bookedIds.contains(seatId) || blocked) {
                throw new SeatAlreadyBookedException("Seat with id " + seatId + " is not available");
            }
            if (row == null) {
                row = ShowSeat.builder().show(show).seat(seat).build();
                row.hold(userId, expiresAt);
                showSeatRepository.save(row);
            } else {
                row.hold(userId, expiresAt);
            }
        }
        return expiresAt;
    }

    private User lockUser(Long userId) {
        return userRepository.lockById(userId)
                .orElseThrow(() -> new NotFoundException("User not found with id: " + userId));
    }

    private Show lockShow(Long showId) {
        return showRepository.lockById(showId)
                .orElseThrow(() -> new NotFoundException("Show not found with id: " + showId));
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
