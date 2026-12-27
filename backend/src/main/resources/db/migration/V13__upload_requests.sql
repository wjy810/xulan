-- Legacy uploads keep NULL. Their completed commands are still replayed from command_log.
-- A request reserves one job even when identical multipart bodies arrive concurrently.
ALTER TABLE upload
    ADD COLUMN request_id VARCHAR(80),
    ADD COLUMN input_hash CHAR(64),
    ADD UNIQUE KEY ux_upload_request (tenant_id,member_id,request_id);
