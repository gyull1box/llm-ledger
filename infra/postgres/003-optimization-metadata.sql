BEGIN;

ALTER TABLE settlement_ledger
    ADD COLUMN IF NOT EXISTS optimization_status varchar(20) NOT NULL DEFAULT 'SKIPPED',
    ADD COLUMN IF NOT EXISTS original_estimated_tokens int NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS saved_tokens int NOT NULL DEFAULT 0;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'settlement_ledger'::regclass
          AND conname = 'settlement_optimization_metadata_check'
    ) THEN
        ALTER TABLE settlement_ledger ADD CONSTRAINT settlement_optimization_metadata_check CHECK (
            optimization_status IN ('SKIPPED', 'ACCEPTED', 'REJECTED')
            AND original_estimated_tokens >= 0
            AND saved_tokens BETWEEN 0 AND original_estimated_tokens
            AND (optimization_status = 'ACCEPTED' OR saved_tokens = 0)
            AND (optimization_status <> 'SKIPPED' OR original_estimated_tokens = 0)
        );
    END IF;
END;
$$;

COMMIT;
