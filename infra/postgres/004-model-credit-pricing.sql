BEGIN;

ALTER TABLE settlement_ledger
    ADD COLUMN IF NOT EXISTS provider text,
    ADD COLUMN IF NOT EXISTS requested_model text,
    ADD COLUMN IF NOT EXISTS executed_model text,
    ADD COLUMN IF NOT EXISTS input_unit_price bigint,
    ADD COLUMN IF NOT EXISTS output_unit_price bigint,
    ADD COLUMN IF NOT EXISTS cached_input_unit_price bigint,
    ADD COLUMN IF NOT EXISTS held_credits bigint GENERATED ALWAYS AS (reserved_credits) STORED,
    ADD COLUMN IF NOT EXISTS settled_credits bigint GENERATED ALWAYS AS (charged_credits) STORED,
    ADD COLUMN IF NOT EXISTS saved_credits bigint NOT NULL DEFAULT 0;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'settlement_ledger'::regclass
          AND conname = 'settlement_model_credit_pricing_check'
    ) THEN
        ALTER TABLE settlement_ledger ADD CONSTRAINT settlement_model_credit_pricing_check CHECK (
            saved_credits BETWEEN 0 AND 9007199254740991
            AND (
                (provider IS NULL AND requested_model IS NULL AND executed_model IS NULL
                    AND input_unit_price IS NULL AND output_unit_price IS NULL
                    AND cached_input_unit_price IS NULL AND saved_credits = 0)
                OR
                (provider IS NOT NULL AND provider IN ('openai', 'anthropic', 'gemini')
                    AND requested_model IS NOT NULL AND btrim(requested_model) <> ''
                    AND executed_model IS NOT NULL AND btrim(executed_model) <> ''
                    AND input_unit_price IS NOT NULL AND input_unit_price BETWEEN 1 AND 9007199254740991
                    AND output_unit_price IS NOT NULL AND output_unit_price BETWEEN 1 AND 9007199254740991
                    AND cached_input_unit_price IS NOT NULL AND cached_input_unit_price BETWEEN 0 AND input_unit_price)
            )
        );
    END IF;
END;
$$;

COMMIT;

