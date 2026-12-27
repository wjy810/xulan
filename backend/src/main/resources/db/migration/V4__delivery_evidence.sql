-- Append-only evidence for pre-flight validation, reopening and withdrawal.
-- Existing deliveries keep the original row identity. Newly approved rows also pin a hash.
ALTER TABLE tenant ADD COLUMN next_batch BIGINT NOT NULL DEFAULT 1;
UPDATE tenant t SET next_batch=COALESCE(
  (SELECT MAX(CAST(SUBSTRING(b.code,3) AS UNSIGNED))+1 FROM distribution_batch b
   WHERE b.tenant_id=t.id AND b.code REGEXP '^B-[0-9]+$'),1);
ALTER TABLE distribution_batch ADD COLUMN activated_at DATETIME(3),
 ADD COLUMN closed_at DATETIME(3), ADD COLUMN close_reason VARCHAR(500);
ALTER TABLE impact_preview ADD COLUMN context_json JSON;
ALTER TABLE delivery ADD COLUMN file_hash CHAR(64), ADD COLUMN preview_line INT,
 ADD COLUMN original_approval_id BIGINT, ADD COLUMN last_attempt_at DATETIME(3),
 ADD COLUMN change_review BOOLEAN NOT NULL DEFAULT FALSE,
 ADD KEY ix_line (tenant_id,batch_id,preview_line),
 ADD KEY ix_replacement (tenant_id,asset_id,device_id,revision_id,status);
UPDATE delivery d JOIN upload u ON u.tenant_id=d.tenant_id AND u.id=d.file_id
 JOIN blob_object f ON f.tenant_id=u.tenant_id AND f.id=u.blob_id SET d.file_hash=f.sha256;
UPDATE delivery SET original_approval_id=approval_id;
ALTER TABLE inbox_item ADD COLUMN served_scope CHAR(64), ADD COLUMN opened_scope CHAR(64),
 ADD KEY ix_inbox_group (tenant_id,batch_id,member_id,file_id,language);
ALTER TABLE inbox_detail ADD KEY ix_details (tenant_id,inbox_id,delivery_id);
ALTER TABLE translation ADD COLUMN draft_id BIGINT, ADD COLUMN draft_note VARCHAR(1000),
 ADD KEY ix_translation_task(tenant_id,translator_id,status);
ALTER TABLE issue ADD COLUMN recall_id BIGINT, ADD COLUMN delivery_id BIGINT,
 ADD COLUMN resolved_by BIGINT, ADD COLUMN resolved_at DATETIME(3);
ALTER TABLE notice ADD COLUMN last_attempt_at DATETIME(3);
CREATE TABLE batch_member (
 tenant_id BIGINT NOT NULL,
 batch_id BIGINT NOT NULL,
 member_id BIGINT NOT NULL,
 department_id BIGINT NOT NULL,
 PRIMARY KEY (tenant_id,batch_id,member_id),
 KEY ix_scoped_batch (tenant_id,department_id,batch_id),
 FOREIGN KEY (tenant_id,batch_id) REFERENCES distribution_batch(tenant_id,id),
 FOREIGN KEY (tenant_id,member_id) REFERENCES member(tenant_id,id)
);
INSERT INTO batch_member(tenant_id,batch_id,member_id,department_id)
 SELECT DISTINCT d.tenant_id,d.batch_id,d.member_id,m.department_id
 FROM delivery d JOIN member m ON m.tenant_id=d.tenant_id AND m.id=d.member_id;
