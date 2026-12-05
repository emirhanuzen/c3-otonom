-- A note of the core on how it sent a command, shown to the operator with the command
-- (e.g. that the altitudes fell back to above home because the drone had no terrain data).
ALTER TABLE command ADD COLUMN note text;
