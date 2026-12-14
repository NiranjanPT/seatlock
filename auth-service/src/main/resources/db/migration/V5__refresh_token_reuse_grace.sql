-- Refresh-token reuse grace window (P16 F-J1). A token rotated less than seatlock.auth.refresh-token.reuse-grace ago
-- (10 s by default) may be presented ONCE more, e.g. by a page reload whose first refresh response never reached the
-- cookie jar. This column records that the one grace use has been spent: a later presentation is reuse again.
ALTER TABLE refresh_tokens
    ADD COLUMN reuse_grace_used_at TIMESTAMPTZ;

-- Only a token exchanged by rotation can use the grace (never a logged-out one, never one revoked for reuse)
ALTER TABLE refresh_tokens
    ADD CONSTRAINT ck_refresh_tokens_reuse_grace
        CHECK (reuse_grace_used_at IS NULL OR revoked_reason = 'ROTATED');
