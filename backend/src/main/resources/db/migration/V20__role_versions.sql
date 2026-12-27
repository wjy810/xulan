ALTER TABLE app_role ADD COLUMN version BIGINT NOT NULL DEFAULT 1;
ALTER TABLE role_grant ADD KEY ix_role_members (tenant_id,role_id,member_id,expires_at);
