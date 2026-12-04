-- Runs once, on the first start of an empty PostgreSQL data volume (docker-entrypoint-initdb.d).
-- One PostgreSQL instance, one database per service: each service owns its schema (managed by its own
-- Flyway migrations) and never reads another service's tables. Services share data only through APIs and events.
CREATE DATABASE authdb;
CREATE DATABASE catalogdb;
CREATE DATABASE bookingdb;
