-- Allocate one free slot for each movie/day that still needs a show.
WITH dates AS (
    SELECT CURRENT_DATE + day AS show_date
    FROM generate_series(0, 6) AS day
), slot_times (slot, start_time, end_time, ticket_price) AS (VALUES
    (0, TIME '09:00', TIME '12:30', 290.0),
    (1, TIME '12:45', TIME '16:15', 330.0),
    (2, TIME '16:30', TIME '20:00', 370.0),
    (3, TIME '20:15', TIME '23:45', 410.0)
), bookable_screens AS (
    SELECT s.id, row_number() OVER (ORDER BY s.id) AS screen_rank,
           count(*) OVER () AS screen_count
    FROM screens s
    WHERE EXISTS (SELECT 1 FROM seats se WHERE se.screen_id = s.id)
), free_slots AS (
    SELECT s.id AS screen_id, d.show_date, t.start_time, t.end_time, t.ticket_price,
           row_number() OVER (
               PARTITION BY d.show_date
               ORDER BY (t.slot + s.screen_rank + (d.show_date - DATE '2000-01-01')) % 4,
                        (s.screen_rank + (d.show_date - DATE '2000-01-01')) % s.screen_count,
                        t.slot
           ) AS position
    FROM dates d
    CROSS JOIN bookable_screens s
    CROSS JOIN slot_times t
    WHERE NOT EXISTS (
        SELECT 1 FROM shows existing
        WHERE existing.screen_id = s.id
          AND existing.show_date BETWEEN d.show_date - 1 AND d.show_date
          AND existing.show_date + existing.start_time < d.show_date + t.end_time
          AND existing.show_date + COALESCE(existing.end_time, TIME '24:00')
              + CASE WHEN existing.end_time < existing.start_time THEN INTERVAL '1 day'
                     ELSE INTERVAL '0 days' END > d.show_date + t.start_time
    )
), missing_shows AS (
    SELECT m.id AS movie_id, d.show_date,
           row_number() OVER (
               PARTITION BY d.show_date ORDER BY m.release_date DESC NULLS LAST, m.id
           ) AS position
    FROM movies m
    CROSS JOIN dates d
    WHERE NOT EXISTS (
        SELECT 1 FROM shows existing
        JOIN bookable_screens s ON s.id = existing.screen_id
        WHERE existing.movie_id = m.id AND existing.show_date = d.show_date
    )
)
INSERT INTO shows (movie_id, screen_id, show_date, start_time, end_time, ticket_price)
SELECT m.movie_id, s.screen_id, s.show_date, s.start_time, s.end_time, s.ticket_price
FROM missing_shows m
JOIN free_slots s ON s.show_date = m.show_date AND s.position = m.position;

-- Backfill missing inventory without releasing any confirmed bookings.
WITH confirmed_seats AS (
    SELECT DISTINCT b.show_id, bs.seat_id
    FROM bookings b
    JOIN booking_seats bs ON bs.booking_id = b.id
    WHERE b.status = 'CONFIRMED'
)
INSERT INTO show_seats (show_id, seat_id, status)
SELECT sh.id, se.id,
       CASE WHEN taken.seat_id IS NULL THEN 'AVAILABLE' ELSE 'BOOKED' END
FROM shows sh
JOIN seats se ON se.screen_id = sh.screen_id
LEFT JOIN confirmed_seats taken ON taken.show_id = sh.id AND taken.seat_id = se.id
WHERE NOT EXISTS (
    SELECT 1 FROM show_seats ss WHERE ss.show_id = sh.id AND ss.seat_id = se.id
)
ON CONFLICT (show_id, seat_id) DO NOTHING;
