-- Business bindings and storage objects have separate lifetimes.
CREATE TABLE blob_object (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 tenant_id BIGINT NOT NULL,
 sha256 CHAR(64) NOT NULL,
 location VARCHAR(100) NOT NULL,
 size BIGINT NOT NULL,
 mime VARCHAR(120) NOT NULL,
 previewable BOOLEAN NOT NULL,
 created_at DATETIME(3) NOT NULL,
 UNIQUE KEY ux_blob_digest (tenant_id,sha256),
 UNIQUE KEY ux_blob_ident (tenant_id,id),
 UNIQUE KEY ux_blob_path (location),
 FOREIGN KEY (tenant_id) REFERENCES tenant(id)
);
CREATE TABLE upload (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 tenant_id BIGINT NOT NULL,
 member_id BIGINT NOT NULL,
 blob_id BIGINT,
 name VARCHAR(255) NOT NULL,
 reserved BIGINT NOT NULL DEFAULT 0,
 status VARCHAR(16) NOT NULL,
 created_at DATETIME(3) NOT NULL,
 updated_at DATETIME(3) NOT NULL,
 UNIQUE KEY ux_upload_ident (tenant_id,id),
 KEY ix_upload_work (tenant_id,member_id,status,id),
 KEY ix_upload_cleanup (status,updated_at),
 FOREIGN KEY (tenant_id,member_id) REFERENCES member(tenant_id,id),
 FOREIGN KEY (tenant_id,blob_id) REFERENCES blob_object(tenant_id,id)
);
CREATE TABLE asset (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 tenant_id BIGINT NOT NULL,
 code VARCHAR(60) NOT NULL,
 title VARCHAR(120) NOT NULL,
 type VARCHAR(16) NOT NULL,
 category_id BIGINT,
 owner_id BIGINT NOT NULL,
 department_id BIGINT NOT NULL,
 level VARCHAR(16) NOT NULL DEFAULT 'RESTRICTED',
 tags JSON NOT NULL,
 summary VARCHAR(2000) NOT NULL DEFAULT '',
 status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
 version BIGINT NOT NULL DEFAULT 1,
 created_at DATETIME(3) NOT NULL,
 updated_at DATETIME(3) NOT NULL,
 UNIQUE KEY ux_asset_code (tenant_id,code),
 UNIQUE KEY ux_asset_ident (tenant_id,id),
 KEY ix_asset_list (tenant_id,status,updated_at,id),
 KEY ix_asset_owner (tenant_id,owner_id,status),
 FOREIGN KEY (tenant_id,category_id) REFERENCES dictionary(tenant_id,id),
 FOREIGN KEY (tenant_id,owner_id) REFERENCES member(tenant_id,id),
 FOREIGN KEY (tenant_id,department_id) REFERENCES dictionary(tenant_id,id)
);
CREATE TABLE revision (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 tenant_id BIGINT NOT NULL,
 asset_id BIGINT NOT NULL,
 number INT,
 parent_id BIGINT,
 status VARCHAR(20) NOT NULL DEFAULT 'DRAFT',
 language VARCHAR(16) NOT NULL,
 general BOOLEAN NOT NULL DEFAULT FALSE,
 change_note VARCHAR(2000) NOT NULL,
 starts_at DATETIME(3),
 ends_at DATETIME(3),
 source_id BIGINT,
 reading_id BIGINT,
 version BIGINT NOT NULL DEFAULT 1,
 author_id BIGINT NOT NULL,
 frozen_snapshot JSON,
 created_at DATETIME(3) NOT NULL,
 updated_at DATETIME(3) NOT NULL,
 UNIQUE KEY ux_revision_number (tenant_id,asset_id,number),
 UNIQUE KEY ux_revision_ident (tenant_id,id),
 KEY ix_revision_asset (tenant_id,asset_id,id),
 FOREIGN KEY (tenant_id,asset_id) REFERENCES asset(tenant_id,id),
 FOREIGN KEY (tenant_id,author_id) REFERENCES member(tenant_id,id),
 FOREIGN KEY (tenant_id,parent_id) REFERENCES revision(tenant_id,id),
 FOREIGN KEY (tenant_id,source_id) REFERENCES upload(tenant_id,id),
 FOREIGN KEY (tenant_id,reading_id) REFERENCES upload(tenant_id,id)
);
CREATE TABLE revision_device (
 tenant_id BIGINT NOT NULL,
 revision_id BIGINT NOT NULL,
 device_id BIGINT NOT NULL,
 PRIMARY KEY (tenant_id,revision_id,device_id),
 FOREIGN KEY (tenant_id,revision_id) REFERENCES revision(tenant_id,id),
 FOREIGN KEY (tenant_id,device_id) REFERENCES dictionary(tenant_id,id)
);
CREATE TABLE collaboration (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 tenant_id BIGINT NOT NULL,
 asset_id BIGINT NOT NULL,
 member_id BIGINT NOT NULL,
 can_comment BOOLEAN NOT NULL,
 can_edit BOOLEAN NOT NULL,
 can_download BOOLEAN NOT NULL,
 expires_at DATETIME(3),
 revoked_at DATETIME(3),
 UNIQUE KEY ux_collaboration (tenant_id,asset_id,member_id),
 FOREIGN KEY (tenant_id,asset_id) REFERENCES asset(tenant_id,id),
 FOREIGN KEY (tenant_id,member_id) REFERENCES member(tenant_id,id)
);
CREATE TABLE annotation (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 tenant_id BIGINT NOT NULL,
 asset_id BIGINT NOT NULL,
 revision_id BIGINT NOT NULL,
 author_id BIGINT NOT NULL,
 parent_id BIGINT,
 body VARCHAR(2000) NOT NULL,
 location VARCHAR(100),
 required BOOLEAN NOT NULL,
 resolved BOOLEAN NOT NULL DEFAULT FALSE,
 resolved_by BIGINT,
 created_at DATETIME(3) NOT NULL,
 UNIQUE KEY ux_annotation_ident (tenant_id,id),
 FOREIGN KEY (tenant_id,asset_id) REFERENCES asset(tenant_id,id),
 FOREIGN KEY (tenant_id,revision_id) REFERENCES revision(tenant_id,id),
 FOREIGN KEY (tenant_id,author_id) REFERENCES member(tenant_id,id),
 FOREIGN KEY (tenant_id,parent_id) REFERENCES annotation(tenant_id,id)
);
CREATE TABLE personal_folder (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 tenant_id BIGINT NOT NULL,
 member_id BIGINT NOT NULL,
 parent_id BIGINT NOT NULL DEFAULT 0,
 name VARCHAR(100) NOT NULL,
 UNIQUE KEY ux_folder (tenant_id,member_id,parent_id,name),
 UNIQUE KEY ux_folder_ident (tenant_id,member_id,id),
 FOREIGN KEY (tenant_id,member_id) REFERENCES member(tenant_id,id)
);
CREATE TABLE folder_item (
 tenant_id BIGINT NOT NULL,
 member_id BIGINT NOT NULL,
 folder_id BIGINT NOT NULL,
 asset_id BIGINT NOT NULL,
 PRIMARY KEY (tenant_id,member_id,folder_id,asset_id),
 FOREIGN KEY (tenant_id,member_id,folder_id) REFERENCES personal_folder(tenant_id,member_id,id),
 FOREIGN KEY (tenant_id,asset_id) REFERENCES asset(tenant_id,id)
);
CREATE TABLE recent_asset (
 tenant_id BIGINT NOT NULL,
 member_id BIGINT NOT NULL,
 asset_id BIGINT NOT NULL,
 accessed_at DATETIME(3) NOT NULL,
 PRIMARY KEY (tenant_id,member_id,asset_id),
 FOREIGN KEY (tenant_id,member_id) REFERENCES member(tenant_id,id),
 FOREIGN KEY (tenant_id,asset_id) REFERENCES asset(tenant_id,id)
);
