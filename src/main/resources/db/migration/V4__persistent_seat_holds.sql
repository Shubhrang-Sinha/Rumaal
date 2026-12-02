ALTER TABLE show_seats
    ADD COLUMN held_by_user_id BIGINT REFERENCES users(id) ON DELETE SET NULL;

CREATE INDEX idx_show_seats_held_by_user
    ON show_seats (held_by_user_id, hold_expires_at)
    WHERE status = 'HOLD';
