-- Movies. genres is a PostgreSQL varchar[] (one row, no join table); the GIN index makes "genres @> ARRAY['Action']"
-- (genre filter) an index lookup instead of a scan.
CREATE TABLE movies (
    id               UUID         PRIMARY KEY,
    title            VARCHAR(200) NOT NULL,
    description      TEXT,
    language         VARCHAR(40)  NOT NULL,
    genres           VARCHAR(30)[] NOT NULL DEFAULT '{}',
    duration_minutes INTEGER      NOT NULL CHECK (duration_minutes > 0),
    rating           VARCHAR(10),
    poster_key       VARCHAR(300),
    release_date     DATE,
    created_at       TIMESTAMPTZ  NOT NULL,
    updated_at       TIMESTAMPTZ  NOT NULL,
    version          BIGINT       NOT NULL DEFAULT 0
);

CREATE INDEX ix_movies_genres ON movies USING GIN (genres);
CREATE INDEX ix_movies_language ON movies (lower(language));
CREATE INDEX ix_movies_release_date ON movies (release_date DESC);
