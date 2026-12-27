-- Existing active and superseded templates keep their IDs, conditions and usage.
ALTER TABLE policy ADD COLUMN draft BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN row_version BIGINT NOT NULL DEFAULT 1,
  ADD COLUMN updated_at DATETIME(3),
  ADD CONSTRAINT ck_policy_state CHECK (NOT (active AND draft)),
  ADD KEY ix_policy_names (tenant_id,department_id,name,active),
  ADD KEY ix_policy_drafts (tenant_id,family,draft);
ALTER TABLE distribution_batch ADD KEY ix_policy_usage (tenant_id,policy_id,created_at,id);
