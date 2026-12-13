BEGIN;

CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE user_credits (
    user_id uuid PRIMARY KEY,
    balance_credits bigint NOT NULL CHECK (balance_credits >= 0),
    initial_credits bigint NOT NULL CHECK (initial_credits >= 0),
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE OR REPLACE FUNCTION capture_initial_credits() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        NEW.initial_credits := COALESCE(NEW.initial_credits, NEW.balance_credits);
    ELSIF NEW.initial_credits IS DISTINCT FROM OLD.initial_credits THEN
        RAISE EXCEPTION 'Initial credits are immutable';
    END IF;
    RETURN NEW;
END;
$$;

CREATE OR REPLACE TRIGGER user_credits_capture_initial
    BEFORE INSERT OR UPDATE OF initial_credits ON user_credits
    FOR EACH ROW EXECUTE FUNCTION capture_initial_credits();

CREATE TABLE settlement_ledger (
    idempotency_key uuid PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES user_credits (user_id),
    request_hash bytea NOT NULL CHECK (octet_length(request_hash) = 32),
    reserved_credits bigint NOT NULL CHECK (reserved_credits >= 0),
    charged_credits bigint NOT NULL CHECK (charged_credits BETWEEN 0 AND reserved_credits),
    released_credits bigint GENERATED ALWAYS AS (reserved_credits - charged_credits) STORED,
    streamed_tokens bigint NOT NULL CHECK (streamed_tokens >= 0),
    outcome text NOT NULL CHECK (outcome IN ('COMPLETED', 'FAILED', 'CANCELLED', 'EXPIRED_RECLAIMED')),
    billing_source text CHECK (billing_source IN ('PRIMARY', 'FALLBACK', 'CACHE')),
    status text GENERATED ALWAYS AS (
        CASE WHEN outcome = 'COMPLETED' AND billing_source = 'CACHE' THEN 'CACHE_HIT'
             WHEN outcome = 'COMPLETED' THEN 'SETTLED'
             ELSE outcome END
    ) STORED,
    pricing_policy_version text,
    model_id text,
    settled_at timestamptz NOT NULL DEFAULT now(),
    optimization_status varchar(20) NOT NULL DEFAULT 'SKIPPED',
    original_estimated_tokens int NOT NULL DEFAULT 0,
    saved_tokens int NOT NULL DEFAULT 0,
    provider text,
    requested_model text,
    executed_model text,
    input_unit_price bigint,
    output_unit_price bigint,
    cached_input_unit_price bigint,
    held_credits bigint GENERATED ALWAYS AS (reserved_credits) STORED,
    settled_credits bigint GENERATED ALWAYS AS (charged_credits) STORED,
    saved_credits bigint NOT NULL DEFAULT 0,
    CONSTRAINT settlement_expired_reclaimed_check CHECK (
        outcome <> 'EXPIRED_RECLAIMED' OR (charged_credits = 0 AND streamed_tokens = 0)
    ),
    CONSTRAINT settlement_model_credit_pricing_check CHECK (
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
    ),
    CONSTRAINT settlement_optimization_metadata_check CHECK (
        optimization_status IN ('SKIPPED', 'ACCEPTED', 'REJECTED')
        AND original_estimated_tokens >= 0
        AND saved_tokens BETWEEN 0 AND original_estimated_tokens
        AND (optimization_status = 'ACCEPTED' OR saved_tokens = 0)
        AND (optimization_status <> 'SKIPPED' OR original_estimated_tokens = 0)
    ),
    CHECK (
        (billing_source IS NULL AND pricing_policy_version IS NULL AND model_id IS NULL
            AND streamed_tokens = 0 AND charged_credits = 0)
        OR
        (billing_source IS NOT NULL AND pricing_policy_version IS NOT NULL AND model_id IS NOT NULL)
    )
);

CREATE INDEX settlement_ledger_user_time_idx
    ON settlement_ledger (user_id, settled_at DESC);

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

CREATE TABLE semantic_cache (
    cache_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES user_credits (user_id),
    cache_namespace text NOT NULL,
    embedding_model text NOT NULL,
    prompt_hash bytea NOT NULL CHECK (octet_length(prompt_hash) = 32),
    embedding vector(1536) NOT NULL CHECK (vector_norm(embedding) > 0),
    response_text text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL CHECK (expires_at > created_at),
    UNIQUE (user_id, cache_namespace, embedding_model, prompt_hash)
);

CREATE INDEX semantic_cache_expiry_idx ON semantic_cache (expires_at);
CREATE INDEX semantic_cache_embedding_cosine_idx
    ON semantic_cache USING hnsw (embedding vector_cosine_ops);

COMMIT;
