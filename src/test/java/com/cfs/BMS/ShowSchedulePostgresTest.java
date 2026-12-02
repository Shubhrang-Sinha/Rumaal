package com.cfs.BMS;

import com.cfs.BMS.service.ShowScheduleService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Properties;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "RUMAAL_TEST_POSTGRES_URL", matches = "jdbc:postgresql:.*")
class ShowSchedulePostgresTest {

    @Test
    void refreshIsRepeatableAndRestoresBookedInventory() {
        var dataSource = new DriverManagerDataSource(
                System.getenv("RUMAAL_TEST_POSTGRES_URL"),
                System.getenv("RUMAAL_TEST_POSTGRES_USER"),
                System.getenv("RUMAAL_TEST_POSTGRES_PASSWORD"));
        var jdbc = new JdbcTemplate(dataSource);
        String schema = "test_seed_" + UUID.randomUUID().toString().replace("-", "");
        var connectionProperties = new Properties();
        connectionProperties.setProperty("currentSchema", schema + ",public");
        dataSource.setConnectionProperties(connectionProperties);

        try {
            Flyway.configure().dataSource(dataSource).schemas(schema).load().migrate();
            var tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
            var schedule = new ShowScheduleService(jdbc);

            tx.executeWithoutResult(status -> schedule.refresh(false));
            assertEquals(0, count(jdbc, "SELECT count(*) FROM movies"));

            assertFalse(schedule.isInitialSeedComplete());
            tx.executeWithoutResult(status -> schedule.seedVenues());
            assertEquals(0, count(jdbc, "SELECT count(*) FROM movies"));
            assertEquals(5, count(jdbc, "SELECT count(*) FROM theaters"));
            assertEquals(10, count(jdbc, "SELECT count(*) FROM screens"));
            assertEquals(250, count(jdbc, "SELECT count(*) FROM seats"));
            assertFalse(schedule.isInitialSeedComplete());

            tx.executeWithoutResult(status -> schedule.refresh(true));
            assertDemoSchedule(jdbc);
            assertTrue(schedule.isInitialSeedComplete());

            Long showId = jdbc.queryForObject("SELECT min(id) FROM shows", Long.class);
            Long seatId = jdbc.queryForObject("SELECT min(seat_id) FROM show_seats WHERE show_id = ?", Long.class, showId);
            Long userId = jdbc.queryForObject(
                    "INSERT INTO users (name, email, password) VALUES ('Test', 'test@example.test', 'unused') RETURNING id",
                    Long.class);
            Long bookingId = jdbc.queryForObject("""
                    INSERT INTO bookings (user_id, show_id, total_price, status, idempotency_key)
                    VALUES (?, ?, 290, 'CONFIRMED', ?) RETURNING id
                    """, Long.class, userId, showId, UUID.randomUUID());
            jdbc.update("INSERT INTO booking_seats (booking_id, seat_id) VALUES (?, ?)", bookingId, seatId);
            jdbc.update("DELETE FROM show_seats WHERE show_id = ? AND seat_id = ?", showId, seatId);

            tx.executeWithoutResult(status -> schedule.refresh(true));
            assertDemoSchedule(jdbc);
            assertEquals(1, count(jdbc, "SELECT count(*) FROM bookings"));
            assertEquals("BOOKED", jdbc.queryForObject(
                    "SELECT status FROM show_seats WHERE show_id = ? AND seat_id = ?", String.class, showId, seatId));
        } finally {
            jdbc.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    private void assertDemoSchedule(JdbcTemplate jdbc) {
        assertEquals(20, count(jdbc, "SELECT count(*) FROM movies"));
        assertEquals(5, count(jdbc, "SELECT count(*) FROM theaters"));
        assertEquals(10, count(jdbc, "SELECT count(*) FROM screens"));
        assertEquals(250, count(jdbc, "SELECT count(*) FROM seats"));
        assertEquals(140, count(jdbc, "SELECT count(*) FROM shows"));
        assertEquals(3500, count(jdbc, "SELECT count(*) FROM show_seats"));
        assertEquals(0, count(jdbc, """
                SELECT count(*) FROM (
                    SELECT movie_id FROM shows
                    GROUP BY movie_id HAVING count(DISTINCT show_date) <> 7
                ) AS incomplete
                """));
        assertEquals(0, count(jdbc, """
                SELECT count(*) FROM shows a
                JOIN shows b ON a.id < b.id AND a.screen_id = b.screen_id AND a.show_date = b.show_date
                WHERE a.start_time < b.end_time AND b.start_time < a.end_time
                """));
    }

    private long count(JdbcTemplate jdbc, String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }
}
