-- Previous import previews remain available for audit, no existing rows are rewritten.
-- Before applying an old UPDATE preview, the operator must explicitly choose the update columns.
ALTER TABLE import_job
    ADD COLUMN source_hash CHAR(64) NULL,
    ADD COLUMN column_map JSON NULL,
    ADD COLUMN update_fields JSON NULL;
