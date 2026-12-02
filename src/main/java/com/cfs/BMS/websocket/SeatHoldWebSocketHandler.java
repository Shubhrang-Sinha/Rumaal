package com.cfs.BMS.websocket;

import com.cfs.BMS.entity.Seat;
import com.cfs.BMS.entity.User;
import com.cfs.BMS.exception.NotFoundException;
import com.cfs.BMS.exception.SeatAlreadyBookedException;
import com.cfs.BMS.security.JwtUtil;
import com.cfs.BMS.service.BookingService;
import com.cfs.BMS.service.UserService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import static com.cfs.BMS.service.BookingService.MAX_HELD_SEATS_PER_USER;

@Component
@RequiredArgsConstructor
@Slf4j
public class SeatHoldWebSocketHandler extends TextWebSocketHandler {

    private final BookingService bookingService;
    private final UserService userService;
    private final JwtUtil jwtUtil;
    private final ObjectMapper objectMapper;

    private final Map<String, SessionContext> sessionsById = new ConcurrentHashMap<>();

    @Override
    public void afterConnectionEstablished(WebSocketSession rawSession) throws Exception {
        Long showId = parseShowId(rawSession);
        if (showId == null) {
            rawSession.close(CloseStatus.BAD_DATA.withReason("Missing or invalid showId"));
            return;
        }

        WebSocketSession session = new ConcurrentWebSocketSessionDecorator(rawSession, 5000, 64 * 1024);
        SessionContext context = new SessionContext(session, showId);
        try {
            long readStarted = System.nanoTime();
            sendAvailability(context, bookingService.getSeatAvailability(showId), readStarted);
            if (session.isOpen()) {
                sessionsById.put(rawSession.getId(), context);
            }
        } catch (NotFoundException ex) {
            sendError(context, null, 404, ex.getMessage());
            rawSession.close(CloseStatus.BAD_DATA.withReason("Show not found"));
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession rawSession, TextMessage message) throws Exception {
        SessionContext context = sessionsById.get(rawSession.getId());
        if (context == null) {
            return;
        }

        JsonNode payload;
        try {
            payload = objectMapper.readTree(message.getPayload());
        } catch (IOException ex) {
            sendError(context, null, 400, "Invalid WebSocket JSON payload");
            return;
        }

        if (payload == null || !payload.isObject()) {
            sendError(context, null, 400, "WebSocket payload must be an object");
            return;
        }
        String type = payload.path("type").asText("");
        String requestId = payload.hasNonNull("requestId") ? payload.get("requestId").asText() : null;

        switch (type) {
            case "AUTH" -> handleAuth(context, requestId, payload.path("token").asText(""));
            case "UPDATE_HOLDS" -> handleUpdateHolds(context, requestId, payload.get("seatIds"));
            default -> sendError(context, requestId, 400, "Unsupported message type: " + type);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession rawSession, CloseStatus status) {
        removeSession(rawSession.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession rawSession, Throwable exception) {
        log.debug("WebSocket transport error for session {}: {}", rawSession.getId(), exception.getMessage());
        removeSession(rawSession.getId());
    }

    // Refresh only subscribed shows. This also observes expiry and writes from other instances.
    @Scheduled(fixedDelay = 1000)
    public void refreshAvailability() {
        var sessionsByShow = sessionsById.values().stream()
                .collect(Collectors.groupingBy(context -> context.showId));
        sessionsByShow.forEach((showId, contexts) -> {
            try {
                long readStarted = System.nanoTime();
                var availability = bookingService.getSeatAvailability(showId);
                contexts.forEach(context -> sendAvailability(context, availability, readStarted));
            } catch (NotFoundException ex) {
                contexts.forEach(context -> {
                    sendError(context, null, 404, ex.getMessage());
                    closeSession(context, CloseStatus.BAD_DATA.withReason("Show not found"));
                });
            } catch (RuntimeException ex) {
                log.warn("Could not load seat availability for show {}", showId, ex);
            }
        });
    }

    private void handleAuth(SessionContext context, String requestId, String token) {
        try {
            String email = jwtUtil.extractEmail(token);
            Instant expiresAt = jwtUtil.extractExpiration(token);
            User user = userService.getUserByEmail(email);
            synchronized (context) {
                context.userId = user.getId();
                context.authExpiresAt = expiresAt;
                context.lastAvailability = null;
                sendJson(context, Map.of("type", "AUTHENTICATED", "showId", context.showId));
            }
        } catch (RuntimeException ex) {
            synchronized (context) {
                context.userId = null;
                context.authExpiresAt = Instant.EPOCH;
                sendError(context, requestId, 401, "Invalid or expired authentication token");
            }
        }
    }

    private void handleUpdateHolds(SessionContext context, String requestId, JsonNode seatIdsNode) {
        Long userId = context.authenticatedUserId();
        if (userId == null) {
            sendError(context, requestId, 401, "Authentication is required to hold seats");
            return;
        }
        if (seatIdsNode == null || !seatIdsNode.isArray()) {
            sendError(context, requestId, 400, "seatIds must be an array");
            return;
        }

        if (seatIdsNode.size() > MAX_HELD_SEATS_PER_USER) {
            sendError(context, requestId, 400, "You can hold up to " + MAX_HELD_SEATS_PER_USER + " seats at a time");
            return;
        }
        List<Long> seatIds = new ArrayList<>();
        for (JsonNode node : seatIdsNode) {
            if (!node.isIntegralNumber() || !node.canConvertToLong() || node.asLong() < 1) {
                sendError(context, requestId, 400, "seatIds must contain valid numeric IDs");
                return;
            }
            seatIds.add(node.asLong());
        }

        try {
            Instant expiresAt = bookingService.updateSeatHolds(context.showId, userId, seatIds);
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("type", "HOLDS_UPDATED");
            response.put("requestId", requestId);
            response.put("showId", context.showId);
            response.put("seatIds", seatIds);
            response.put("expiresAt", expiresAt.toString());
            synchronized (context) {
                context.lastHoldUpdate = System.nanoTime();
                context.lastAvailability = null;
                sendJson(context, response);
            }
        } catch (SeatAlreadyBookedException ex) {
            sendError(context, requestId, 409, ex.getMessage());
        } catch (NotFoundException ex) {
            sendError(context, requestId, 404, ex.getMessage());
        } catch (IllegalArgumentException ex) {
            sendError(context, requestId, 400, ex.getMessage());
        }
    }

    private void sendAvailability(SessionContext context, BookingService.SeatAvailability availability, long readStarted) {
        synchronized (context) {
            // Prevent a read that began before a local hold update from following its acknowledgement.
            if (context.lastHoldUpdate != null && readStarted - context.lastHoldUpdate < 0) {
                return;
            }
            Long userId = context.authenticatedUserId();
            var availableIds = availability.availableSeats(userId).stream().map(Seat::getId).toList();
            var heldIds = availability.heldSeatIds(userId);
            var payload = Map.<String, Object>of(
                    "type", "SEAT_AVAILABILITY",
                    "showId", context.showId,
                    "availableSeatIds", availableIds,
                    "myHeldSeatIds", heldIds,
                    "maxSeats", MAX_HELD_SEATS_PER_USER);

            Instant now = Instant.now();
            if (!payload.equals(context.lastAvailability) || !context.lastSentAt.plusSeconds(25).isAfter(now)) {
                context.lastAvailability = payload;
                context.lastSentAt = now;
                sendJson(context, payload);
            }
        }
    }

    private void sendError(SessionContext context, String requestId, int status, String detail) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "ERROR");
        payload.put("requestId", requestId);
        payload.put("status", status);
        payload.put("detail", detail);
        sendJson(context, payload);
    }

    private void sendJson(SessionContext context, Map<String, Object> payload) {
        if (!context.session.isOpen()) {
            removeSession(context.session.getId());
            return;
        }
        try {
            context.session.sendMessage(new TextMessage(objectMapper.writeValueAsString(payload)));
        } catch (IOException | IllegalStateException ex) {
            log.debug("Failed sending WebSocket message to session {}: {}", context.session.getId(), ex.getMessage());
            closeSession(context, CloseStatus.SERVER_ERROR);
        }
    }

    private void removeSession(String sessionId) {
        sessionsById.remove(sessionId);
    }

    private void closeSession(SessionContext context, CloseStatus status) {
        removeSession(context.session.getId());
        try {
            context.session.close(status);
        } catch (IOException ex) {
            log.debug("Could not close seat WebSocket session {}", context.session.getId(), ex);
        }
    }

    private Long parseShowId(WebSocketSession session) {
        if (session.getUri() == null) {
            return null;
        }
        String raw = UriComponentsBuilder.fromUri(session.getUri()).build().getQueryParams().getFirst("showId");
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static final class SessionContext {
        private final WebSocketSession session;
        private final Long showId;
        private Long userId;
        private Instant authExpiresAt = Instant.EPOCH;
        private Instant lastSentAt = Instant.EPOCH;
        private Long lastHoldUpdate;
        private Map<String, Object> lastAvailability;

        private synchronized Long authenticatedUserId() {
            return authExpiresAt.isAfter(Instant.now()) ? userId : null;
        }

        private SessionContext(WebSocketSession session, Long showId) {
            this.session = session;
            this.showId = showId;
        }
    }
}
