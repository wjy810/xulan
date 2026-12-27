-- Existing OPEN/RESOLVED tickets retain their state and evidence. A handling deadline is separate from signing.
ALTER TABLE issue
  ADD COLUMN version BIGINT NOT NULL DEFAULT 1,
  ADD COLUMN assignee_id BIGINT,
  ADD COLUMN assigned_at DATETIME(3),
  ADD COLUMN due_at DATETIME(3),
  ADD COLUMN closed_at DATETIME(3),
  ADD COLUMN closed_by BIGINT,
  ADD COLUMN close_reason VARCHAR(500),
  ADD KEY ix_handling_queue (tenant_id,assignee_id,status,due_at,id),
  ADD KEY ix_handling_member (tenant_id,member_id,inbox_id,type,status),
  ADD CONSTRAINT fk_issue_handler FOREIGN KEY (tenant_id,assignee_id) REFERENCES member(tenant_id,id),
  ADD CONSTRAINT fk_issue_closed_by FOREIGN KEY (tenant_id,closed_by) REFERENCES member(tenant_id,id);
