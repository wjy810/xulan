-- NULL retains the original department subtree and optional single job, including historical global policies.
-- Each new audience belongs to one immutable, approved policy version. Roll back with the pre-upgrade
-- snapshot and its matching server. An older binary cannot enforce the new per-person restrictions.
ALTER TABLE policy ADD COLUMN audience JSON NULL;
