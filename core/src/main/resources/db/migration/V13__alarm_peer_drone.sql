-- The second drone of an alarm about a pair of drones (COLLISION_RISK, docs/design/carpisma-uyarisi.md):
-- one alarm per pair, drone_id is the smaller id and peer_drone_id the larger one. Null for every alarm
-- about a single drone, also for every row written before this migration.
ALTER TABLE alarm ADD COLUMN peer_drone_id integer;

-- GET /api/alarms?droneId=N matches drone_id = N or peer_drone_id = N.
CREATE INDEX idx_alarm_peer_cleared ON alarm (peer_drone_id, cleared_at);
