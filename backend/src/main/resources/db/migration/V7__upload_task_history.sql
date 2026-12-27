-- Additive fields. Prior uploads use the size of their stored object when available.
-- Failed legacy entries have no retained file, so leave their original size unknown.
ALTER TABLE upload
    ADD COLUMN input_size BIGINT NULL,
    ADD COLUMN failure_hint VARCHAR(240) NULL;
