-- Existing revisions keep their original source and reading binding. Empty means no attachments.
CREATE TABLE revision_attachment (
 tenant_id BIGINT NOT NULL,
 revision_id BIGINT NOT NULL,
 upload_id BIGINT NOT NULL,
 ordinal_no INT NOT NULL,
 PRIMARY KEY (tenant_id,revision_id,upload_id),
 UNIQUE KEY ux_attachment_order (tenant_id,revision_id,ordinal_no),
 KEY ix_attachment_file (tenant_id,upload_id),
 FOREIGN KEY (tenant_id,revision_id) REFERENCES revision(tenant_id,id),
 FOREIGN KEY (tenant_id,upload_id) REFERENCES upload(tenant_id,id)
);
