package com.cfs.BMS.websocket;

import com.cfs.BMS.dto.BookingRequest;
import com.cfs.BMS.dto.LoginRequest;
import com.cfs.BMS.dto.UserRequest;
import com.cfs.BMS.entity.City;
import com.cfs.BMS.entity.Movie;
import com.cfs.BMS.entity.Screen;
import com.cfs.BMS.entity.Seat;
import com.cfs.BMS.entity.Show;
import com.cfs.BMS.entity.ShowSeat;
import com.cfs.BMS.entity.Theater;
import com.cfs.BMS.enums.SeatHoldStatus;
import com.cfs.BMS.enums.SeatType;
import com.cfs.BMS.exception.SeatAlreadyBookedException;
import com.cfs.BMS.repository.CityRepository;
import com.cfs.BMS.repository.MovieRepository;
import com.cfs.BMS.repository.ScreenRepository;
import com.cfs.BMS.repository.SeatRepository;
import com.cfs.BMS.repository.ShowRepository;
import com.cfs.BMS.repository.ShowSeatRepository;
import com.cfs.BMS.repository.TheaterRepository;
import com.cfs.BMS.service.UserService;
import com.cfs.BMS.service.BookingService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class SeatHoldWebSocketIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired private UserService userService;
    @Autowired private BookingService bookingService;
    @Autowired private CityRepository cityRepository;
    @Autowired private TheaterRepository theaterRepository;
    @Autowired private ScreenRepository screenRepository;
    @Autowired private SeatRepository seatRepository;
    @Autowired private MovieRepository movieRepository;
    @Autowired private ShowRepository showRepository;
    @Autowired private ShowSeatRepository showSeatRepository;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void seatHoldsAreExclusiveAndBroadcastReleaseAndExpiry() throws Exception {
        String email1 = "ws1+" + UUID.randomUUID() + "@x.com";
        String email2 = "ws2+" + UUID.randomUUID() + "@x.com";
        var user1 = userService.register(new UserRequest("U1", email1, "password123", "991"));
        var user2 = userService.register(new UserRequest("U2", email2, "password123", "992"));
        String token1 = userService.login(new LoginRequest(email1, "password123"));
        String token2 = userService.login(new LoginRequest(email2, "password123"));

        City city = cityRepository.save(City.builder().name("WS" + UUID.randomUUID()).state("S").build());
        Theater theater = theaterRepository.save(Theater.builder().name("T").address("A").city(city).build());
        Screen screen = screenRepository.save(Screen.builder().name("S1").totalSeats(12).theater(theater).build());
        List<Seat> seats = new ArrayList<>();
        for (int i = 1; i <= 11; i++) {
            seats.add(seatRepository.save(Seat.builder()
                    .seatNumber("A" + i).row("A").col(i).seatType(SeatType.REGULAR).screen(screen).build()));
        }
        Movie movie = movieRepository.save(Movie.builder()
                .title("WS Movie").genre("Action").language("Hindi").durationMinutes(120).build());
        Show show = showRepository.save(Show.builder().movie(movie).screen(screen)
                .showDate(LocalDate.now()).startTime(LocalTime.of(10, 0)).endTime(LocalTime.of(12, 0))
                .ticketPrice(250.0).build());
        for (Seat seat : seats) {
            showSeatRepository.save(ShowSeat.builder().show(show).seat(seat).status(SeatHoldStatus.AVAILABLE).build());
        }

        StandardWebSocketClient client = new StandardWebSocketClient();
        BlockingQueue<JsonNode> q1 = new LinkedBlockingQueue<>();
        BlockingQueue<JsonNode> q2 = new LinkedBlockingQueue<>();
        String url = "ws://localhost:" + port + "/api/ws/seats?showId=" + show.getId();

        try (WebSocketSession s1 = connect(client, url, q1);
             WebSocketSession s2 = connect(client, url, q2)) {

            Long firstSeatId = seats.get(0).getId();
            assertNotNull(pollUntil(q1, n -> "SEAT_AVAILABILITY".equals(n.path("type").asText())));
            assertNotNull(pollUntil(q2, n -> "SEAT_AVAILABILITY".equals(n.path("type").asText())));
            sendHold(s1, "anonymous", List.of(firstSeatId));
            assertEquals(401, response(q1, "anonymous").path("status").asInt());

            s1.sendMessage(new TextMessage(objectMapper.writeValueAsString(Map.of("type", "AUTH", "token", token1))));
            s2.sendMessage(new TextMessage(objectMapper.writeValueAsString(Map.of("type", "AUTH", "token", token2))));
            assertNotNull(pollUntil(q1, n -> "AUTHENTICATED".equals(n.path("type").asText())));
            assertNotNull(pollUntil(q2, n -> "AUTHENTICATED".equals(n.path("type").asText())));

            Instant beforeHold = Instant.now();
            sendHold(s1, "race-1", List.of(firstSeatId));
            sendHold(s2, "race-2", List.of(firstSeatId));
            JsonNode result1 = response(q1, "race-1");
            JsonNode result2 = response(q2, "race-2");
            boolean firstWon = "HOLDS_UPDATED".equals(result1.path("type").asText());
            JsonNode winnerResult = firstWon ? result1 : result2;
            JsonNode loserResult = firstWon ? result2 : result1;
            assertEquals("HOLDS_UPDATED", winnerResult.path("type").asText());
            assertEquals(409, loserResult.path("status").asInt());
            assertFalse(Instant.parse(winnerResult.path("expiresAt").asText()).isBefore(beforeHold.plusSeconds(300)));
            var winnerUser = firstWon ? user1 : user2;
            var loserUser = firstWon ? user2 : user1;
            var winnerSocket = firstWon ? s1 : s2;
            var loserSocket = firstWon ? s2 : s1;
            var winnerQueue = firstWon ? q1 : q2;
            var loserQueue = firstWon ? q2 : q1;

            JsonNode updateForLoser = pollUntil(loserQueue, n -> "SEAT_AVAILABILITY".equals(n.path("type").asText())
                    && !toLongList(n.get("availableSeatIds")).contains(firstSeatId));
            assertNotNull(updateForLoser, "Other user should see held seat removed from availableSeatIds");
            assertTrue(toLongList(updateForLoser.get("myHeldSeatIds")).isEmpty());

            Long secondSeatId = seats.get(1).getId();
            sendHold(loserSocket, "hold-other-seat", List.of(secondSeatId));
            assertEquals("HOLDS_UPDATED", response(loserQueue, "hold-other-seat").path("type").asText());
            sendHold(loserSocket, "conflicting-replacement", List.of(firstSeatId));
            assertEquals(409, response(loserQueue, "conflicting-replacement").path("status").asInt());
            assertEquals(List.of(secondSeatId), bookingService.getSeatAvailability(show.getId())
                    .heldSeatIds(loserUser.getId()));

            List<Long> elevenSeatIds = seats.stream().map(Seat::getId).toList();
            sendHold(winnerSocket, "too-many", elevenSeatIds);
            assertEquals(400, response(winnerQueue, "too-many").path("status").asInt());

            Show secondShow = showRepository.save(Show.builder().movie(movie).screen(screen)
                    .showDate(LocalDate.now()).startTime(LocalTime.of(13, 0)).endTime(LocalTime.of(15, 0))
                    .ticketPrice(250.0).build());
            assertThrows(IllegalArgumentException.class, () -> bookingService.updateSeatHolds(
                    secondShow.getId(), winnerUser.getId(), elevenSeatIds.subList(0, 10)));
            assertDoesNotThrow(() -> bookingService.updateSeatHolds(
                    secondShow.getId(), winnerUser.getId(), elevenSeatIds.subList(0, 9)));

            sendHold(winnerSocket, "release", List.of());
            assertEquals("HOLDS_UPDATED", response(winnerQueue, "release").path("type").asText());
            JsonNode releasedForLoser = pollUntil(loserQueue, n -> "SEAT_AVAILABILITY".equals(n.path("type").asText())
                    && toLongList(n.get("availableSeatIds")).contains(firstSeatId));
            assertNotNull(releasedForLoser, "Other user should see deselected seat become available again");

            sendHold(winnerSocket, "hold-again", List.of(firstSeatId));
            assertEquals("HOLDS_UPDATED", response(winnerQueue, "hold-again").path("type").asText());
            assertNotNull(pollUntil(loserQueue, n -> "SEAT_AVAILABILITY".equals(n.path("type").asText())
                    && !toLongList(n.get("availableSeatIds")).contains(firstSeatId)));
            winnerSocket.close();
            ShowSeat persistedHold = showSeatRepository.findByShowId(show.getId()).stream()
                    .filter(row -> winnerUser.getId().equals(row.getHeldByUserId())).findFirst().orElseThrow();
            persistedHold.setHoldExpiresAt(Instant.now().minusSeconds(1));
            showSeatRepository.saveAndFlush(persistedHold);

            BookingRequest expiredBooking = new BookingRequest(
                    winnerUser.getId(), show.getId(), List.of(firstSeatId), UUID.randomUUID());
            assertThrows(SeatAlreadyBookedException.class, () -> bookingService.createBooking(expiredBooking));
            assertNotNull(pollUntil(loserQueue, n -> "SEAT_AVAILABILITY".equals(n.path("type").asText())
                    && toLongList(n.get("availableSeatIds")).contains(firstSeatId)));
            sendHold(loserSocket, "take-after-expiry", List.of(firstSeatId));
            assertEquals("HOLDS_UPDATED", response(loserQueue, "take-after-expiry").path("type").asText());
            var booking = bookingService.createBooking(new BookingRequest(
                    loserUser.getId(), show.getId(), List.of(firstSeatId), UUID.randomUUID()));
            assertFalse(bookingService.getAvailableSeats(show.getId(), loserUser.getId()).stream()
                    .anyMatch(seat -> firstSeatId.equals(seat.getId())));
            bookingService.cancelBooking(booking.getId());
            assertTrue(bookingService.getAvailableSeats(show.getId(), loserUser.getId()).stream()
                    .anyMatch(seat -> firstSeatId.equals(seat.getId())));
        }
    }

    private void sendHold(WebSocketSession session, String requestId, List<Long> seatIds) throws Exception {
        session.sendMessage(new TextMessage(objectMapper.writeValueAsString(Map.of(
                "type", "UPDATE_HOLDS", "requestId", requestId, "seatIds", seatIds))));
    }

    private JsonNode response(BlockingQueue<JsonNode> queue, String requestId) throws InterruptedException {
        List<JsonNode> otherFrames = new ArrayList<>();
        try {
            JsonNode response = pollUntil(queue, frame -> {
                if (requestId.equals(frame.path("requestId").asText())) {
                    return true;
                }
                otherFrames.add(frame);
                return false;
            });
            assertNotNull(response, "No response for " + requestId);
            return response;
        } finally {
            queue.addAll(otherFrames);
        }
    }

    private WebSocketSession connect(StandardWebSocketClient client, String url, BlockingQueue<JsonNode> queue)
            throws Exception {
        return client.execute(new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
                queue.offer(objectMapper.readTree(message.getPayload()));
            }
        }, url).get(5, TimeUnit.SECONDS);
    }

    private JsonNode pollUntil(BlockingQueue<JsonNode> queue, Predicate<JsonNode> predicate) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            long remainingMs = Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
            JsonNode next = queue.poll(remainingMs, TimeUnit.MILLISECONDS);
            if (next != null && predicate.test(next)) {
                return next;
            }
        }
        return null;
    }

    private List<Long> toLongList(JsonNode arrayNode) {
        List<Long> ids = new ArrayList<>();
        if (arrayNode != null && arrayNode.isArray()) {
            arrayNode.forEach(n -> ids.add(n.asLong()));
        }
        return ids;
    }
}
