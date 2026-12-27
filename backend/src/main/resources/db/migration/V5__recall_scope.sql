-- A business file can be retired before any batch exists. Preserve the exact affected sources.
ALTER TABLE recall MODIFY COLUMN batch_id BIGINT NULL, ADD COLUMN asset_id BIGINT,
 ADD COLUMN bindings JSON, ADD KEY ix_recall (tenant_id,asset_id,executed_at);
UPDATE recall r JOIN distribution_batch b ON b.tenant_id=r.tenant_id AND b.id=r.batch_id
 JOIN revision v ON v.tenant_id=b.tenant_id AND v.id=b.revision_id SET r.asset_id=v.asset_id;
CREATE TABLE recall_line (
 tenant_id BIGINT NOT NULL,
 recall_id BIGINT NOT NULL,
 delivery_id BIGINT NOT NULL,
 batch_id BIGINT NOT NULL,
 prior_status VARCHAR(16) NOT NULL,
 downloaded BOOLEAN NOT NULL DEFAULT FALSE,
 notice_id BIGINT,
 PRIMARY KEY(tenant_id,recall_id,delivery_id),
 KEY ix_recalled_batch (tenant_id,batch_id,recall_id),
 FOREIGN KEY (tenant_id,delivery_id) REFERENCES delivery(tenant_id,id),
 FOREIGN KEY (tenant_id,batch_id) REFERENCES distribution_batch(tenant_id,id)
);
ALTER TABLE member_change ADD COLUMN resolved_at DATETIME(3), ADD COLUMN resolved_by BIGINT;
ALTER TABLE issue ADD KEY ix_issue_owner (tenant_id,member_id,status,id);
ALTER TABLE approval ADD KEY ix_submissions (tenant_id,applicant_id,id);
ALTER TABLE revision_scope ADD KEY ix_current_revision (tenant_id,revision_id,device_id);
