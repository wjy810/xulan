-- Existing annotations lack a reliable resolution time. Keep them NULL rather than fabricating a timestamp.
ALTER TABLE annotation ADD COLUMN resolved_at DATETIME(3);
-- The recall header and detail retain the impact preview and audit trail. A tombstone
-- additionally prevents a delayed plan from activating the same retired binding again.
CREATE TABLE retired_scope (
 tenant_id BIGINT NOT NULL,
 revision_id BIGINT NOT NULL,
 device_id BIGINT NOT NULL,
 recall_id BIGINT NOT NULL,
 retired_at DATETIME(3) NOT NULL,
 PRIMARY KEY(tenant_id,revision_id,device_id),
 KEY ix_retirement_recall(tenant_id,recall_id),
 FOREIGN KEY(tenant_id,revision_id) REFERENCES revision(tenant_id,id),
 FOREIGN KEY(recall_id) REFERENCES recall(id)
);
