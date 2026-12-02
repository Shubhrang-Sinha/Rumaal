package com.cfs.BMS.websocket;

import com.cfs.BMS.entity.User;
import com.cfs.BMS.event.ShowSeatAvailabilityChangedEvent;
import com.cfs.BMS.exception.NotFoundException;
import com.cfs.BMS.exception.SeatAlreadyBookedException;
import com.cfs.BMS.security.JwtUtil;
import com.cfs.BMS.service.BookingService;
import com.cfs.BMS.service.InMemorySeatHoldService;
import com.cfs.BMS.service.UserService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Component
@RequiredArgsConstructor
@Slf4j
public class SeatHoldWebSocketHandler extends TextWebSocketHandler {

    private final BookingService bookingService;
    private final InMemorySeatHoldService seatHoldService;
    private final UserService userService;
    private final JwtUtil jwtUtil;
    private final ObjectMapper objectMapper;

    private final Map<String, SessionContext> sessionsById = new ConcurrentHashMap<>();
    private final Map<Long, Set<SessionContext>> sessionsByShow = new ConcurrentHashMap<>();

    @Override
    public void afterConnectionEstablished(WebSocketSession rawSession) throws Exception {
        Long showId = parseShowId(rawSession);
        if (showId == null) {
            rawSession.close(CloseStatus.BAD_DATA.withReason("Missing or invalid showId"));
            return;
        }

        WebSocketSession session = new ConcurrentWebSocketSessionDecorator(rawSession, 5000, 64 * 1024);
        SessionContext context = new SessionContext(session, showId);
        sessionsById.put(rawSession.getId(), context);
        sessionsByShow.computeIfAbsent(showId, ignored -> ConcurrentHashMap.newKeySet()).add(context);

        try {
            List<Long> baseAvailable = bookingService.getPersistentlyAvailableSeatIds(showId);
            sendAvailability(context, baseAvailable);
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

    @EventListener
    public void onShowSeatAvailabilityChanged(ShowSeatAvailabilityChangedEvent event) {
        Long showId = event.showId();
        Set<SessionContext> contexts = sessionsByShow.get(showId);
        if (contexts == null || contexts.isEmpty()) {
            return;
        }

        List<Long> baseAvailable;
        try {
            baseAvailable = bookingService.getPersistentlyAvailableSeatIds(showId);
        } catch (RuntimeException ex) {
            log.warn("Could not load availability for show {}: {}", showId, ex.getMessage());
            return;
        }

        for (SessionContext context : contexts) {
            sendAvailability(context, baseAvailable);
        }
    }

    private void handleAuth(SessionContext context, String requestId, String token) {
        if (token == null || token.isBlank() || !jwtUtil.isValid(token)) {
            context.userId = null;
            sendError(context, requestId, 401, "Invalid or expired authentication token");
            return;
        }
        try {
            String email = jwtUtil.extractEmail(token);
            User user = userService.getUserByEmail(email);
            context.userId = user.getId();
            List<Long> baseAvailable = bookingService.getPersistentlyAvailableSeatIds(context.showId);
            sendAvailability(context, baseAvailable);
        } catch (RuntimeException ex) {
            context.userId = null;
            sendError(context, requestId, 401, "Could not authenticate WebSocket session");
        }
    }

    private void handleUpdateHolds(SessionContext context, String requestId, JsonNode seatIdsNode) {
        Long userId = context.userId;
        if (userId == null) {
            sendError(context, requestId, 401, "Authentication is required to hold seats");
            return;
        }
        if (seatIdsNode == null || !seatIdsNode.isArray()) {
            sendError(context, requestId, 400, "seatIds must be an array");
            return;
        }

        List<Long> seatIds = new ArrayList<>();
        for (JsonNode node : seatIdsNode) {
            if (node == null || !node.canConvertToLong()) {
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
            sendJson(context, response);
        } catch (SeatAlreadyBookedException ex) {
            sendError(context, requestId, 409, ex.getMessage());
        } catch (NotFoundException ex) {
            sendError(context, requestId, 404, ex.getMessage());
        } catch (IllegalArgumentException ex) {
            sendError(context, requestId, 400, ex.getMessage());
        }
    }

    private void sendAvailability(SessionContext context, List<Long> baseAvailable) {
        Set<Long> heldByOthers = seatHoldService.getHeldSeatIds(context.showId, context.userId);
        List<Long> availableSeatIds = baseAvailable.stream()
                .filter(id -> !heldByOthers.contains(id))
                .toList();
        Set<Long> myHeldSeatIds = seatHoldService.getUserHeldSeatIds(context.showId, context.userId);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "SEAT_AVAILABILITY");
        payload.put("showId", context.showId);
        payload.put("availableSeatIds", availableSeatIds);
        payload.put("myHeldSeatIds", myHeldSeatIds);
        payload.put("maxSeats", InMemorySeatHoldService.MAX_HELD_SEATS_PER_USER);
        sendJson(context, payload);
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
            removeSession(context.session.getId());
        }
    }

    private void removeSession(String sessionId) {
        SessionContext removed = sessionsById.remove(sessionId);
        if (removed == null) {
            return;
        }
        Set<SessionContext> contexts = sessionsByShow.get(removed.showId);
        if (contexts != null) {
            contexts.remove(removed);
            if (contexts.isEmpty()) {
                sessionsByShow.remove(removed.showId, contexts);
            }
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
        private volatile Long userId;

        private SessionContext(WebSocketSession session, Long showId) {
            this.session = session;
            this.showId = showId;
        }
    }
}
