-- Empty-schema installation. The pilot schema is owned by Flyway.
CREATE TABLE tenant (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 code VARCHAR(40) NOT NULL UNIQUE,
 name VARCHAR(100) NOT NULL,
 timezone VARCHAR(64) NOT NULL DEFAULT 'Asia/Shanghai',
 languages JSON NOT NULL,
 contact VARCHAR(120) NOT NULL DEFAULT '',
 capacity BIGINT NOT NULL DEFAULT 10737418240,
 catalog_version BIGINT NOT NULL DEFAULT 1,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

CREATE TABLE dictionary (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 tenant_id BIGINT NOT NULL,
 kind VARCHAR(20) NOT NULL,
 code VARCHAR(60) NOT NULL,
 name VARCHAR(100) NOT NULL,
 parent_id BIGINT NOT NULL DEFAULT 0,
 active BOOLEAN NOT NULL DEFAULT TRUE,
 UNIQUE KEY ux_dict_code (tenant_id,kind,code),
 UNIQUE KEY ux_dict_name (tenant_id,kind,parent_id,name),
 UNIQUE KEY ux_dict_tenant (tenant_id,id),
 FOREIGN KEY (tenant_id) REFERENCES tenant(id)
);

CREATE TABLE member (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 tenant_id BIGINT NOT NULL,
 employee_no VARCHAR(50) NOT NULL,
 name VARCHAR(80) NOT NULL,
 department_id BIGINT NOT NULL,
 job_id BIGINT NOT NULL,
 region_id BIGINT,
 language VARCHAR(16),
 manager_id BIGINT,
 status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
 employed BOOLEAN NOT NULL DEFAULT TRUE,
 timezone VARCHAR(64) NOT NULL DEFAULT 'Asia/Shanghai',
 password_hash VARCHAR(100),
 activation_hash CHAR(64),
 activation_expiry DATETIME(3),
 version BIGINT NOT NULL DEFAULT 1,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 UNIQUE KEY ux_member_no (tenant_id,employee_no),
 UNIQUE KEY ux_member_tenant (tenant_id,id),
 KEY ix_members (tenant_id,department_id,job_id,status),
 FOREIGN KEY (tenant_id,department_id) REFERENCES dictionary(tenant_id,id),
 FOREIGN KEY (tenant_id,job_id) REFERENCES dictionary(tenant_id,id),
 FOREIGN KEY (tenant_id,region_id) REFERENCES dictionary(tenant_id,id),
 FOREIGN KEY (tenant_id,manager_id) REFERENCES member(tenant_id,id)
);

CREATE TABLE service_device (
 tenant_id BIGINT NOT NULL,
 member_id BIGINT NOT NULL,
 device_id BIGINT NOT NULL,
 PRIMARY KEY (tenant_id,member_id,device_id),
 FOREIGN KEY (tenant_id,member_id) REFERENCES member(tenant_id,id),
 FOREIGN KEY (tenant_id,device_id) REFERENCES dictionary(tenant_id,id)
);

CREATE TABLE app_role (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 tenant_id BIGINT NOT NULL,
 code VARCHAR(40) NOT NULL,
 name VARCHAR(80) NOT NULL,
 permissions JSON NOT NULL,
 builtin BOOLEAN NOT NULL DEFAULT FALSE,
 UNIQUE KEY ux_role_code (tenant_id,code),
 UNIQUE KEY ux_role_ident (tenant_id,id),
 FOREIGN KEY (tenant_id) REFERENCES tenant(id)
);

CREATE TABLE role_grant (
 tenant_id BIGINT NOT NULL,
 member_id BIGINT NOT NULL,
 role_id BIGINT NOT NULL,
 scope_id BIGINT NOT NULL DEFAULT 0,
 expires_at DATETIME(3),
 PRIMARY KEY (tenant_id,member_id,role_id,scope_id),
 FOREIGN KEY (tenant_id,member_id) REFERENCES member(tenant_id,id),
 FOREIGN KEY (tenant_id,role_id) REFERENCES app_role(tenant_id,id)
);

CREATE TABLE session_token (
 token_hash CHAR(64) PRIMARY KEY,
 tenant_id BIGINT NOT NULL,
 member_id BIGINT NOT NULL,
 csrf_hash CHAR(64) NOT NULL,
 expires_at DATETIME(3) NOT NULL,
 KEY ix_sessions_expiry (expires_at),
 FOREIGN KEY (tenant_id,member_id) REFERENCES member(tenant_id,id)
);

CREATE TABLE import_job (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 tenant_id BIGINT NOT NULL,
 member_id BIGINT NOT NULL,
 mode VARCHAR(10) NOT NULL,
 catalog_version BIGINT NOT NULL,
 rows_json JSON NOT NULL,
 valid BOOLEAN NOT NULL,
 committed_at DATETIME(3),
 created_at DATETIME(3) NOT NULL,
 FOREIGN KEY (tenant_id,member_id) REFERENCES member(tenant_id,id)
);

CREATE TABLE command_log (
 tenant_id BIGINT NOT NULL,
 actor_id BIGINT NOT NULL,
 operation VARCHAR(120) NOT NULL,
 request_id VARCHAR(80) NOT NULL,
 content_hash CHAR(64) NOT NULL,
 response JSON,
 created_at DATETIME(3) NOT NULL,
 PRIMARY KEY (tenant_id,actor_id,operation,request_id),
 KEY ix_request (tenant_id,actor_id,request_id)
);

CREATE TABLE audit_event (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 tenant_id BIGINT NOT NULL,
 actor_id BIGINT NOT NULL,
 actor VARCHAR(100) NOT NULL,
 action VARCHAR(80) NOT NULL,
 object_type VARCHAR(40) NOT NULL,
 object_id BIGINT NOT NULL,
 detail VARCHAR(1500) NOT NULL,
 reason VARCHAR(500),
 request_id VARCHAR(80) NOT NULL,
 created_at DATETIME(3) NOT NULL,
 KEY ix_audit (tenant_id,created_at,id),
 KEY ix_audit_object (tenant_id,object_type,object_id,id),
 KEY ix_audit_actor (tenant_id,actor_id,id)
);

CREATE TABLE notice (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 tenant_id BIGINT NOT NULL,
 member_id BIGINT NOT NULL,
 title VARCHAR(180) NOT NULL,
 body VARCHAR(600) NOT NULL,
 path VARCHAR(300) NOT NULL,
 unique_key VARCHAR(160) NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
 attempts INT NOT NULL DEFAULT 0,
 created_at DATETIME(3) NOT NULL,
 sent_at DATETIME(3),
 read_at DATETIME(3),
 UNIQUE KEY ux_notice (tenant_id,member_id,unique_key),
 KEY ix_notice_inbox (tenant_id,member_id,status,id),
 KEY ix_outbox (status,id),
 FOREIGN KEY (tenant_id,member_id) REFERENCES member(tenant_id,id)
);

CREATE TABLE member_change (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 tenant_id BIGINT NOT NULL,
 member_id BIGINT NOT NULL,
 reason VARCHAR(500) NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
 resolution VARCHAR(500),
 created_at DATETIME(3) NOT NULL,
 KEY ix_changes (tenant_id,status,id),
 FOREIGN KEY (tenant_id,member_id) REFERENCES member(tenant_id,id)
);
