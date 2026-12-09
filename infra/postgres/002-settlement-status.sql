ALTER TABLE settlement_ledger ADD COLUMN IF NOT EXISTS status text GENERATED ALWAYS AS (
    CASE WHEN outcome = 'COMPLETED' AND billing_source = 'CACHE' THEN 'CACHE_HIT'
         WHEN outcome = 'COMPLETED' THEN 'SETTLED'
         ELSE outcome END
) STORED;
