-- Short coordination leases only. The business tables, not the leases, own task progress.
-- tenant 0 is reserved for database-wide maintenance, without any business data.
CREATE TABLE work_lease (
  tenant_id BIGINT NOT NULL,
  task_key VARCHAR(40) NOT NULL,
  object_id BIGINT NOT NULL,
  holder VARCHAR(40) NOT NULL,
  expires_at DATETIME(3) NOT NULL,
  PRIMARY KEY (tenant_id,task_key,object_id),
  KEY ix_lease_expiry(expires_at)
);
ALTER TABLE delivery
  ADD COLUMN retry_after DATETIME(3),
  ADD COLUMN transient_failures INT NOT NULL DEFAULT 0,
  ADD KEY ix_pending_work(tenant_id,batch_id,status,member_id,retry_after);
ALTER TABLE notice ADD KEY ix_due_dedup(tenant_id,unique_key);
