-- How serious an event of an operation's log is (docs/contracts/operation-events-v1.md):
--   INFO: the normal course of things;
--   WARN: nothing was sent to a drone (yet): its command was deferred or the drone was skipped;
--   ERROR: a command was refused, failed, expired or timed out.
-- The name of the Java enum OperationEventSeverity. The events logged before are INFO.
ALTER TABLE operation_event
    ADD COLUMN severity varchar(8) NOT NULL DEFAULT 'INFO'
        CONSTRAINT operation_event_severity_check CHECK (severity IN ('INFO', 'WARN', 'ERROR'));
