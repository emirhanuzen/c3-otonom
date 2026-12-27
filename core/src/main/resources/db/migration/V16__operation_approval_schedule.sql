-- Approval flow and scheduled start of operations (docs/design/saatli-operasyon.md).
--   status: gains ONAY_BEKLIYOR (submitted) and ONAYLANDI (approved); only an approved operation is started.
--   planned_start_at: when the operator wants it to start; null: no schedule.
--   start_deadline_at: planned_start_at plus the missed window, fixed at approval.
--   schedule_state: WAITING, READY, BLOCKED or MISSED for an approved scheduled operation; null otherwise.
--   preflight_failures: one failed check per line, as of preflight_at.
--   submitted_by / approved_by / rejected_by: a typed name until there are users (RBAC).
ALTER TABLE operation DROP CONSTRAINT ck_operation_status;
ALTER TABLE operation ADD CONSTRAINT ck_operation_status CHECK (status IN
    ('PLANNED', 'ONAY_BEKLIYOR', 'ONAYLANDI', 'ACTIVE', 'PAUSED', 'COMPLETED', 'ABORTED'));

ALTER TABLE operation
    ADD COLUMN planned_start_at   timestamptz,
    ADD COLUMN start_deadline_at  timestamptz,
    ADD COLUMN auto_start         boolean     NOT NULL DEFAULT false,
    ADD COLUMN schedule_state     varchar(16)
        CONSTRAINT ck_operation_schedule_state CHECK (schedule_state IN ('WAITING', 'READY', 'BLOCKED', 'MISSED')),
    ADD COLUMN preflight_failures text,
    ADD COLUMN preflight_at       timestamptz,
    ADD COLUMN submitted_at       timestamptz,
    ADD COLUMN submitted_by       text,
    ADD COLUMN approved_at        timestamptz,
    ADD COLUMN approved_by        text,
    ADD COLUMN rejected_at        timestamptz,
    ADD COLUMN rejected_by        text,
    ADD COLUMN rejection_reason   text;
