-- Export tickets hold a filter and an integrity check, never a second copy of the employee list.
-- Existing batches and audit records do not need backfilling. Old applications can ignore this table.
CREATE TABLE batch_export (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL,
    actor_id BIGINT NOT NULL,
    batch_id BIGINT NOT NULL,
    selection_json JSON NOT NULL,
    content_hash CHAR(64) NOT NULL,
    row_count INT NOT NULL,
    created_at DATETIME(3) NOT NULL,
    expires_at DATETIME(3) NOT NULL,
    KEY ix_export_recent (tenant_id,actor_id,batch_id,expires_at),
    FOREIGN KEY (tenant_id,actor_id) REFERENCES member(tenant_id,id),
    FOREIGN KEY (tenant_id,batch_id) REFERENCES distribution_batch(tenant_id,id)
);
