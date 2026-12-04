-- Why a refresh token was revoked, so a token that comes back can be judged correctly:
--   ROTATED: exchanged for a new one. Seeing it again means a copy exists: reuse, revoke the whole family.
--   LOGOUT:  its session was ended by the user. Seeing it again is a stale client, not theft.
--   REUSE:   revoked because a sibling in its family was reused.
ALTER TABLE refresh_tokens
    ADD COLUMN revoked_reason VARCHAR(20) CHECK (revoked_reason IN ('ROTATED', 'LOGOUT', 'REUSE'));

-- Rows revoked before this migration have no recorded reason. ROTATED keeps reuse detection on for them, the safe side.
UPDATE refresh_tokens SET revoked_reason = 'ROTATED' WHERE revoked_at IS NOT NULL;

-- A reason exactly when the token is revoked
ALTER TABLE refresh_tokens
    ADD CONSTRAINT ck_refresh_tokens_revoked_reason CHECK ((revoked_at IS NULL) = (revoked_reason IS NULL));
