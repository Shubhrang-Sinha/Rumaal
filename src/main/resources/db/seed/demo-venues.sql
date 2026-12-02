-- Venue fixtures (cities, theaters, screens, seats), applied transactionally after Flyway migrations.
INSERT INTO cities (name, state) VALUES
('Mumbai', 'Maharashtra'),
('Delhi', 'Delhi'),
('Bangalore', 'Karnataka'),
('Hyderabad', 'Telangana'),
('Chennai', 'Tamil Nadu'),
('Pune', 'Maharashtra'),
('Kolkata', 'West Bengal'),
('Ahmedabad', 'Gujarat')
ON CONFLICT (name) DO NOTHING;

WITH demo_theaters (city, name, address) AS (VALUES
    ('Mumbai', 'PVR Phoenix Palladium', 'Lower Parel, Mumbai'),
    ('Delhi', 'PVR Director''s Cut', 'Vasant Kunj, New Delhi'),
    ('Bangalore', 'INOX Mantri Square', 'Malleshwaram, Bangalore'),
    ('Hyderabad', 'AMB Cinemas', 'Gachibowli, Hyderabad'),
    ('Chennai', 'Sathyam Cinemas', 'Royapettah, Chennai')
)
INSERT INTO theaters (name, address, city_id)
SELECT seed.name, seed.address, c.id
FROM demo_theaters seed
JOIN cities c ON c.name = seed.city
WHERE NOT EXISTS (
    SELECT 1 FROM theaters t WHERE t.city_id = c.id AND t.name = seed.name
);

WITH demo_screens (city, theater, name) AS (VALUES
    ('Mumbai', 'PVR Phoenix Palladium', 'IMAX Laser 1'),
    ('Mumbai', 'PVR Phoenix Palladium', 'Dolby Atmos Audi 2'),
    ('Delhi', 'PVR Director''s Cut', 'Gold Class Audi 1'),
    ('Delhi', 'PVR Director''s Cut', 'PXL Audi 2'),
    ('Bangalore', 'INOX Mantri Square', 'Insignia VIP Screen'),
    ('Bangalore', 'INOX Mantri Square', 'IMAX Laser Audi 2'),
    ('Hyderabad', 'AMB Cinemas', 'Screen 1 Superplex'),
    ('Hyderabad', 'AMB Cinemas', 'Screen 2 Superplex'),
    ('Chennai', 'Sathyam Cinemas', 'Main Screen - RDX'),
    ('Chennai', 'Sathyam Cinemas', 'Studio 5 Luxury')
), screen_fixtures AS (
    SELECT seed.name, t.id AS theater_id
    FROM demo_screens seed
    JOIN cities c ON c.name = seed.city
    JOIN LATERAL (
        SELECT id FROM theaters
        WHERE city_id = c.id AND name = seed.theater
        ORDER BY id
        LIMIT 1
    ) t ON true
), new_screens AS (
    INSERT INTO screens (name, total_seats, theater_id)
    SELECT f.name, 25, f.theater_id
    FROM screen_fixtures f
    WHERE NOT EXISTS (
        SELECT 1 FROM screens s WHERE s.theater_id = f.theater_id AND s.name = f.name
    )
    RETURNING id
), demo_screen_ids AS (
    SELECT id FROM new_screens
    UNION ALL
    SELECT s.id
    FROM screens s
    JOIN screen_fixtures f ON f.theater_id = s.theater_id AND f.name = s.name
), seat_rows (seat_row, seat_type, seat_count) AS (VALUES
    ('A', 'REGULAR', 10), ('B', 'PREMIUM', 10), ('C', 'VIP', 5)
)
INSERT INTO seats (seat_number, seat_row, seat_col, seat_type, screen_id)
SELECT r.seat_row || col, r.seat_row, col, r.seat_type, s.id
FROM demo_screen_ids s
CROSS JOIN seat_rows r
CROSS JOIN LATERAL generate_series(1, r.seat_count) AS col
WHERE NOT EXISTS (
    SELECT 1 FROM seats se WHERE se.screen_id = s.id AND se.seat_number = r.seat_row || col
);
