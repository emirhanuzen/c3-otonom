-- Telemetry fields the flight replay needs (docs/design/3d-gorunum.md, 2.6 and K3). All nullable and
-- without a default, so adding them only changes the catalog and does not rewrite the existing rows;
-- those keep NULL, which the replay shows as unknown.
--   vn, ve, vd:             ground velocity north / east / down, m/s (velocity.vn/ve/vd; vd positive descending)
--   roll, pitch:            degrees (attitude; roll positive with the right wing down, pitch positive nose up)
--   home_lat/lon/alt_msl:   the autopilot's home (home)
--   terrain_height:         metres above mean sea level of the ground under the drone (terrain, only when OK)
--   mission_seq:            the mission item flown to (status.missionSeq)
--   rtl_altitude_m:         the RTL altitude above home, metres (simFaults.rtlAltitudeM for now; K6)
ALTER TABLE telemetry
    ADD COLUMN vn             double precision,
    ADD COLUMN ve             double precision,
    ADD COLUMN vd             double precision,
    ADD COLUMN roll           double precision,
    ADD COLUMN pitch          double precision,
    ADD COLUMN home_lat       double precision,
    ADD COLUMN home_lon       double precision,
    ADD COLUMN home_alt_msl   double precision,
    ADD COLUMN terrain_height double precision,
    ADD COLUMN mission_seq    integer,
    ADD COLUMN rtl_altitude_m double precision;
