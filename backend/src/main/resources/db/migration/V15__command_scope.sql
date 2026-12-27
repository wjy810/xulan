-- A scoped supervisor may remind a subset of a batch. Keep only the selected delivery
-- identifiers for future access checks, never the submitted request body or credentials.
-- Earlier records have no scope. They require authority over the entire batch on replay.
ALTER TABLE command_log ADD COLUMN subject_ids JSON NULL;
