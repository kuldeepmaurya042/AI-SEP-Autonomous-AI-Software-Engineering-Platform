-- Phase 6: system alerts for administrators (ERR-06 provider credentials refused, ERR-09 execution host
-- unreachable or back).
ALTER TABLE notifications DROP CONSTRAINT notifications_type_check;
ALTER TABLE notifications ADD CONSTRAINT notifications_type_check
    CHECK (type IN ('QUESTION_AWAITING_ANSWER','APPROVAL_PENDING','JOB_SUCCEEDED','JOB_FAILED','JOB_PAUSED',
                    'PERMISSION_CHANGED','OPT_IN_CHANGED','SECURITY_ALERT','BUDGET_THRESHOLD','SYSTEM_ALERT'));
