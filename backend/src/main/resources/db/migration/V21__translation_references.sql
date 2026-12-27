-- Existing tasks have no copied draft. A reference is tied to an immutable language revision.
-- Preserve these columns when rolling application code back. Never rebind or delete an upload.
ALTER TABLE translation
  ADD COLUMN reference_task_id BIGINT NULL,
  ADD COLUMN reference_number INT NULL,
  ADD CONSTRAINT fk_translation_reference FOREIGN KEY (tenant_id,reference_task_id,reference_number)
    REFERENCES translation_revision(tenant_id,translation_id,number),
  ADD CONSTRAINT ck_translation_reference CHECK ((reference_task_id IS NULL) = (reference_number IS NULL));
