-- Keep existing departments unassigned until an administrator confirms their lead.
-- Devices without a confirmed product retain the original parent_id = 0.
ALTER TABLE dictionary
    ADD COLUMN leader_id BIGINT NULL,
    ADD KEY ix_dictionary_lead (tenant_id,leader_id),
    ADD CONSTRAINT fk_dictionary_lead FOREIGN KEY (tenant_id,leader_id) REFERENCES member(tenant_id,id);
