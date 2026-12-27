-- Short-lived, non-reversible bucket keys only. No password, employee number, IP or token.
-- Independent of sessions and grants. A rollback can leave this table unused.
CREATE TABLE auth_attempt (
 bucket CHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 attempts INT NOT NULL,
 resets_at DATETIME(3) NOT NULL,
 KEY ix_auth_reset (resets_at)
);
