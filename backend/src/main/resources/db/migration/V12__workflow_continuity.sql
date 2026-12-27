-- Old archived rows have no reliable pre-archive state. Do not invent it.
ALTER TABLE revision ADD COLUMN archived_from VARCHAR(20),
    ADD COLUMN restored_from_id BIGINT,
    ADD CONSTRAINT fk_restored_revision FOREIGN KEY (tenant_id,restored_from_id) REFERENCES revision(tenant_id,id);

ALTER TABLE translation ADD COLUMN version BIGINT NOT NULL DEFAULT 1;
ALTER TABLE notice ADD COLUMN next_attempt_at DATETIME(3),
    ADD KEY ix_retry_notice (status,next_attempt_at,id);
ALTER TABLE approval ADD KEY ix_assignment_queue (tenant_id,status,id);

-- Correct the execution label only. Closed evidence, cancelled rows, grants and receipts stay intact.
UPDATE distribution_batch b SET b.status='DELIVERED'
WHERE b.status='PARTIAL' AND b.activated_at IS NOT NULL AND b.followup<>'EXCEPTION'
AND EXISTS(SELECT 1 FROM delivery d WHERE d.tenant_id=b.tenant_id AND d.batch_id=b.id AND d.status='DELIVERED')
AND NOT EXISTS(SELECT 1 FROM delivery d WHERE d.tenant_id=b.tenant_id AND d.batch_id=b.id AND d.status NOT IN ('DELIVERED','CANCELLED'));
