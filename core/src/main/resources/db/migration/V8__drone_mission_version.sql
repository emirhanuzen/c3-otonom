-- The version of the mission that was uploaded to the drone: the mission's updated_at at the time
-- of the upload. When the mission is edited later (updated_at changes) the drone still flies the
-- old version until it is uploaded again. NULL: assigned before this column existed (unknown).
ALTER TABLE drone_mission ADD COLUMN mission_version timestamptz;
