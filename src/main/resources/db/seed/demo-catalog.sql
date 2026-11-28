-- Demo fixtures, applied transactionally after Flyway migrations.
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

WITH demo_movies (title, description, genre, language, duration_minutes, rating, release_date, poster_url) AS (VALUES
('Pushpa 2: The Rule', 'The clash between Pushpa Raj and Bhanwar Singh Shekhawat escalates into an all-out territorial war.', 'Action', 'Telugu', 165, 9.2, '2024-12-05', 'https://image.tmdb.org/t/p/original/bhxZj3y59cK7JtGdV285dhDRaMe.jpg'),
('Stree 2', 'A headless monstrous demon known as Sarkata terrifies Chanderi, forcing the gang to seek unexpected help.', 'Horror', 'Hindi', 147, 8.5, '2024-08-15', 'https://image.tmdb.org/t/p/original/nfnhwfUEFuSOxxf4jDdBlY6Lccw.jpg'),
('Kalki 2898 AD', 'Set in a post-apocalyptic world in the year 2898 AD, a modern avatar of Vishnu descends to protect the world.', 'Sci-Fi', 'Telugu', 181, 8.1, '2024-06-27', 'https://image.tmdb.org/t/p/original/4P3K5medethmTlsuN7UN5bmnATq.jpg'),
('Jawan', 'A high-voltage emotional action journey of a man who is set to rectify the wrongs in the society.', 'Action', 'Hindi', 169, 7.8, '2023-09-07', 'https://image.tmdb.org/t/p/original/gTV8RAYEKDcRwn4TFbUZfRk5Nsj.jpg'),
('Animal', 'A toxic and intense relationship between a father and son leads to violent consequences and family feuds.', 'Drama', 'Hindi', 201, 7.6, '2023-12-01', 'https://image.tmdb.org/t/p/original/14zedCaF044yj3at1TJ2uHpaNQD.jpg'),
('RRR', 'A fearless warrior and an ambitious officer in British India come together to forge an unforgettable friendship.', 'Action', 'Telugu', 187, 8.7, '2022-03-25', 'https://image.tmdb.org/t/p/original/nEufeZlyAOLqO2brrs0yeF1lgXO.jpg'),
('Baahubali 2: The Conclusion', 'Shiva, the son of Bahubali, learns about his royal heritage and seeks vengeance against Bhallaladeva.', 'Action', 'Telugu', 167, 8.8, '2017-04-28', 'https://image.tmdb.org/t/p/original/21sC2assImQIYCEDA84Qh9d1RsK.jpg'),
('K.G.F: Chapter 2', 'In the blood-soaked Kolar Gold Fields, Rocky''s name strikes fear into his foes, but the government views him as a threat.', 'Action', 'Kannada', 168, 8.4, '2022-04-14', 'https://image.tmdb.org/t/p/original/au6Nq6kVr9NFICzpmYtMSyDA3Gi.jpg'),
('Kantara', 'When greed paves the way for betrayal and wrath, a young tribal champion takes up the mantle of his ancestors.', 'Drama', 'Kannada', 148, 8.2, '2022-09-30', 'https://image.tmdb.org/t/p/original/lqkaDoxdKC9PhLtIfAdAVCtQTvM.jpg'),
('Vikram', 'A special agent investigates a murder committed by a masked group of serial killers leading to a drug syndicate.', 'Thriller', 'Tamil', 175, 8.3, '2022-06-03', 'https://image.tmdb.org/t/p/original/774UV1aCURb4s4JfEFg3IEMu5Zj.jpg'),
('Leo', 'A mild-mannered cafe owner in Himachal Pradesh is mistaken for a ruthless gangster by a drug cartel.', 'Action', 'Tamil', 164, 7.3, '2023-10-19', 'https://image.tmdb.org/t/p/original/t1oAdt8JjUs4sHEBvE8fKtjV7er.jpg'),
('Jailer', 'A retired police officer must return to action when his son disappears during an investigation into an idol smuggling ring.', 'Action', 'Tamil', 168, 7.5, '2023-08-10', 'https://image.tmdb.org/t/p/original/p933oBZpchdX8KA29gPVKBxGlyU.jpg'),
('3 Idiots', 'Two friends embark on a quest for a lost buddy who inspired them to think independently during engineering college.', 'Comedy', 'Hindi', 170, 8.4, '2009-12-25', 'https://image.tmdb.org/t/p/original/66A9MqXOyVFCssoloscw79z8Tew.jpg'),
('Dangal', 'Former wrestler Mahavir Singh Phogat trains his young daughters Geeta and Babita to become world-class gold medalists.', 'Drama', 'Hindi', 161, 8.3, '2016-12-23', 'https://image.tmdb.org/t/p/original/3n8888uKuaxPBBuDUqJhfhrWlgA.jpg'),
('PK', 'An innocent alien stranded on Earth questions the dogmas and blind superstitions created by human religious leaders.', 'Comedy', 'Hindi', 153, 8.1, '2014-12-19', 'https://image.tmdb.org/t/p/original/uqoAHhuKZnWxzXbXSUycgpLPmUW.jpg'),
('Bajrangi Bhaijaan', 'A devoted man with a golden heart takes on the impossible task of escorting a mute Pakistani girl back to her family.', 'Drama', 'Hindi', 159, 8.1, '2015-07-17', 'https://image.tmdb.org/t/p/original/hGIlHgQC2RnS8xTlE3nuTDXanYC.jpg'),
('Drishyam 2', 'Seven years after the case was closed, a series of unexpected events threatens to uncover the truth buried by Georgekutty.', 'Thriller', 'Hindi', 140, 8.2, '2022-11-18', 'https://image.tmdb.org/t/p/original/pcuGo5KfNkGhftnb1uFEXCN4Gpa.jpg'),
('Pathaan', 'An exiled RAW agent returns to take down a private terror outfit threatening India with a deadly synthetic biological weapon.', 'Action', 'Hindi', 146, 7.1, '2023-01-25', 'https://image.tmdb.org/t/p/original/m1b97ofvnYpCH9uGguML986eUfS.jpg'),
('Gadar 2', 'During the Indo-Pakistani War of 1971, Tara Singh braves enemy territory once again to rescue his captured son.', 'Action', 'Hindi', 170, 7.5, '2023-08-11', 'https://image.tmdb.org/t/p/original/unmYQ3t03AnS492iE9rWwV35N7t.jpg'),
('Pushpa: The Rise', 'A laborer rises through the ranks of a red sandalwood smuggling syndicate, making formidable enemies along the way.', 'Action', 'Telugu', 179, 7.6, '2021-12-17', 'https://image.tmdb.org/t/p/original/oaRk2HgOirEeNuDCwwScmq7rKvS.jpg')
)
INSERT INTO movies (title, description, genre, language, duration_minutes, rating, release_date, poster_url)
SELECT seed.title, seed.description, seed.genre, seed.language, seed.duration_minutes,
       seed.rating, seed.release_date::date, seed.poster_url
FROM demo_movies seed
WHERE NOT EXISTS (SELECT 1 FROM movies m WHERE lower(m.title) = lower(seed.title));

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
