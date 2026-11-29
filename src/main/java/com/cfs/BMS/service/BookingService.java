package com.cfs.BMS.service;


import com.cfs.BMS.dto.BookingRequest;
import com.cfs.BMS.entity.*;
import com.cfs.BMS.enums.BookingStatus;
import com.cfs.BMS.enums.SeatHoldStatus;
import com.cfs.BMS.exception.ConflictException;
import com.cfs.BMS.exception.NotFoundException;
import com.cfs.BMS.exception.SeatAlreadyBookedException;
import com.cfs.BMS.repository.BookingRepository;
import com.cfs.BMS.repository.SeatRepository;
import com.cfs.BMS.repository.ShowSeatRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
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

    /**
     * Concurrency-safe booking:
     * 1. Idempotency short-circuit (safe retries).
     * 2. PESSIMISTIC_WRITE lock on show_seats rows for (showId, seatIds).
     * 3. Validate seat belongs to show's screen + status AVAILABLE.
     * 4. Mark BOOKED + persist Booking in same TX. Unique (show_id,seat_id)
     *    + idempotency_key guard rails at DB level.
     */
    @Transactional
    public Booking createBooking(BookingRequest request) {
        if (request.getSeatIds() == null || request.getSeatIds().isEmpty())
            throw new IllegalArgumentException("seatIds must not be empty");
        Set<Long> distinct = new HashSet<>(request.getSeatIds());
        if (distinct.size() != request.getSeatIds().size())
            throw new IllegalArgumentException("Duplicate seatIds in request");

        UUID key = request.getIdempotencyKey();
        if (key != null) {
            var existing = bookingRepository.findByIdempotencyKey(key);
            if (existing.isPresent()) return existing.get();
        }

        User user = userService.getUserById(request.getUserId());
        Show show = showService.getShowById(request.getShowId());
        List<Long> seatIds = List.copyOf(distinct);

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
}
