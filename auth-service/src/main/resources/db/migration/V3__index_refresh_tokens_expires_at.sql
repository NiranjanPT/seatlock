-- Housekeeping deletes expired refresh tokens hourly (RefreshTokenHousekeeping): "WHERE expires_at < now()" reads
-- this index instead of scanning the whole table.
CREATE INDEX ix_refresh_tokens_expires_at ON refresh_tokens (expires_at);
