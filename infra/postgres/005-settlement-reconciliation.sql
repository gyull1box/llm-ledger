BEGIN;

ALTER TABLE settlement_ledger DROP CONSTRAINT IF EXISTS settlement_ledger_outcome_check;
ALTER TABLE settlement_ledger ADD CONSTRAINT settlement_ledger_outcome_check
    CHECK (outcome IN ('COMPLETED', 'FAILED', 'CANCELLED', 'EXPIRED_RECLAIMED'));
ALTER TABLE settlement_ledger DROP CONSTRAINT IF EXISTS settlement_expired_reclaimed_check;
ALTER TABLE settlement_ledger ADD CONSTRAINT settlement_expired_reclaimed_check
    CHECK (outcome <> 'EXPIRED_RECLAIMED' OR (charged_credits = 0 AND streamed_tokens = 0));

CREATE TABLE IF NOT EXISTS reconciliation_audit_log (
    reconciliation_id uuid PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES user_credits (user_id),
    expected_credits bigint NOT NULL CHECK (expected_credits >= 0),
    observed_credits bigint,
    difference_credits numeric GENERATED ALWAYS AS (expected_credits::numeric - observed_credits::numeric) STORED,
    repair_requested boolean NOT NULL DEFAULT false,
    repair_status text NOT NULL DEFAULT 'OBSERVED'
        CHECK (repair_status IN ('OBSERVED', 'PENDING', 'APPLIED', 'SKIPPED')),
    created_at timestamptz NOT NULL DEFAULT now(),
    repaired_at timestamptz,
    CHECK (repair_requested OR repair_status = 'OBSERVED'),
    CHECK ((repair_status = 'APPLIED') = (repaired_at IS NOT NULL))
);

CREATE INDEX IF NOT EXISTS reconciliation_audit_user_time_idx
    ON reconciliation_audit_log (user_id, created_at DESC);

COMMIT;