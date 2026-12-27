-- Altitude band and soft delete of the no-fly zones (docs/design/3d-gorunum.md, 2.6 and K2).
--   floor_m, ceiling_m: metres; NULL floor: from the ground up, NULL ceiling: no ceiling
--   altitude_ref:       what both are measured from: AGL (above the ground, the default) or MSL
--   deleted_at:         when the zone was deleted; a deleted zone is effective nowhere any more, its row stays
--                       so that the flight replay can show the zones of the replayed moment
-- The band is only drawn (3D view). Alarms, route planning and the onboard fences treat a zone as before, at
-- every altitude.
ALTER TABLE geofence
    ADD COLUMN floor_m      double precision,
    ADD COLUMN ceiling_m    double precision,
    ADD COLUMN altitude_ref varchar(3) NOT NULL DEFAULT 'AGL',
    ADD COLUMN deleted_at   timestamptz;

-- Imported military areas and airports: from the ground up, no ceiling.
UPDATE geofence SET floor_m = 0 WHERE source = 'OSM';

ALTER TABLE geofence
    ADD CONSTRAINT ck_geofence_altitude_ref CHECK (altitude_ref IN ('AGL', 'MSL')),
    ADD CONSTRAINT ck_geofence_altitude CHECK (floor_m IS NULL OR ceiling_m IS NULL OR ceiling_m > floor_m);

-- An imported zone that was deleted and comes back is a new row: the old one keeps its own lifetime.
ALTER TABLE geofence DROP CONSTRAINT uq_geofence_source_external_id;
CREATE UNIQUE INDEX uq_geofence_source_external_id ON geofence (source, external_id) WHERE deleted_at IS NULL;
