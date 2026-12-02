package com.cfs.BMS.websocket;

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
import com.cfs.BMS.repository.CityRepository;
import com.cfs.BMS.repository.MovieRepository;
import com.cfs.BMS.repository.ScreenRepository;
import com.cfs.BMS.repository.SeatRepository;
import com.cfs.BMS.repository.ShowRepository;
import com.cfs.BMS.repository.ShowSeatRepository;
import com.cfs.BMS.repository.TheaterRepository;
import com.cfs.BMS.service.UserService;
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
    @Autowired private CityRepository cityRepository;
    @Autowired private TheaterRepository theaterRepository;
    @Autowired private ScreenRepository screenRepository;
    @Autowired private SeatRepository seatRepository;
    @Autowired private MovieRepository movieRepository;
    @Autowired private ShowRepository showRepository;
    @Autowired private ShowSeatRepository showSeatRepository;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void seatHoldBroadcastsToOtherUsersAndEnforcesTenSeatCap() throws Exception {
        String email1 = "ws1+" + UUID.randomUUID() + "@x.com";
        String email2 = "ws2+" + UUID.randomUUID() + "@x.com";
        userService.register(new UserRequest("U1", email1, "password123", "991"));
        userService.register(new UserRequest("U2", email2, "password123", "992"));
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

            assertNotNull(pollUntil(q1, n -> "SEAT_AVAILABILITY".equals(n.path("type").asText())));
            assertNotNull(pollUntil(q2, n -> "SEAT_AVAILABILITY".equals(n.path("type").asText())));

            s1.sendMessage(new TextMessage(objectMapper.writeValueAsString(Map.of("type", "AUTH", "token", token1))));
            s2.sendMessage(new TextMessage(objectMapper.writeValueAsString(Map.of("type", "AUTH", "token", token2))));
            assertNotNull(pollUntil(q1, n -> "SEAT_AVAILABILITY".equals(n.path("type").asText())));
            assertNotNull(pollUntil(q2, n -> "SEAT_AVAILABILITY".equals(n.path("type").asText())));

            Long firstSeatId = seats.get(0).getId();
            s1.sendMessage(new TextMessage(objectMapper.writeValueAsString(Map.of(
                    "type", "UPDATE_HOLDS",
                    "requestId", "req-1",
                    "seatIds", List.of(firstSeatId)))));

            JsonNode ack1 = pollUntil(q1, n -> "HOLDS_UPDATED".equals(n.path("type").asText())
                    && "req-1".equals(n.path("requestId").asText()));
            assertNotNull(ack1);

            JsonNode updateForUser2 = pollUntil(q2, n -> "SEAT_AVAILABILITY".equals(n.path("type").asText())
                    && !toLongList(n.get("availableSeatIds")).contains(firstSeatId));
            assertNotNull(updateForUser2, "Other user should see held seat removed from availableSeatIds");

            List<Long> elevenSeatIds = seats.stream().map(Seat::getId).toList();
            s1.sendMessage(new TextMessage(objectMapper.writeValueAsString(Map.of(
                    "type", "UPDATE_HOLDS",
                    "requestId", "req-11",
                    "seatIds", elevenSeatIds))));

            JsonNode capError = pollUntil(q1, n -> "ERROR".equals(n.path("type").asText())
                    && "req-11".equals(n.path("requestId").asText()));
            assertNotNull(capError);
            assertEquals(400, capError.path("status").asInt());

            s1.sendMessage(new TextMessage(objectMapper.writeValueAsString(Map.of(
                    "type", "UPDATE_HOLDS",
                    "requestId", "req-clear",
                    "seatIds", List.of()))));

            JsonNode releasedForUser2 = pollUntil(q2, n -> "SEAT_AVAILABILITY".equals(n.path("type").asText())
                    && toLongList(n.get("availableSeatIds")).contains(firstSeatId));
            assertNotNull(releasedForUser2, "Other user should see deselected seat become available again");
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
