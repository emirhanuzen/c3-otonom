-- The drones of an operation and the mission each one flies in it (docs/design/operasyon-katmani.md).
--   mission_id: null for a spare; deleting a mission leaves its drones in the operation as spares.
-- A drone is in at most one ACTIVE or PAUSED operation; OperationService checks that, since it
-- depends on the status of the operation.
CREATE TABLE operation_drone (
    operation_id bigint      NOT NULL REFERENCES operation (id) ON DELETE CASCADE,
    drone_id     integer     NOT NULL,
    mission_id   bigint      REFERENCES mission (id) ON DELETE SET NULL,
    joined_at    timestamptz NOT NULL,
    PRIMARY KEY (operation_id, drone_id)
);

CREATE INDEX idx_operation_drone_drone_id ON operation_drone (drone_id);
CREATE INDEX idx_operation_drone_mission_id ON operation_drone (mission_id);
