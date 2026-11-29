package com.cfs.BMS.controller;


import com.cfs.BMS.dto.BookingRequest;
import com.cfs.BMS.entity.Booking;
import com.cfs.BMS.entity.Seat;
import com.cfs.BMS.entity.User;
import com.cfs.BMS.service.BookingService;
import com.cfs.BMS.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping({"/api/bookings", "/api/v1/bookings"})
@RequiredArgsConstructor
@Tag(name = "Booking Management", description = "Endpoints for creating and managing movie ticket bookings")
public class BookingController {

    private final BookingService bookingService;
    private final UserService userService;

    @PostMapping
    @Operation(summary = "Create a new booking (idempotent via Idempotency-Key or body key)")
    public ResponseEntity<Booking> createBooking(@Valid @RequestBody BookingRequest request,
                                                @RequestHeader(value = "Idempotency-Key", required = false) String idemHeader,
                                                Principal principal) {
        if (principal != null) {
            User authUser = userService.getUserByEmail(principal.getName());
            request.setUserId(authUser.getId());
        }
        if (request.getIdempotencyKey() == null && idemHeader != null) {
            try { request.setIdempotencyKey(java.util.UUID.fromString(idemHeader)); }
            catch (IllegalArgumentException ignored) { }
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(bookingService.createBooking(request));
    }
}
