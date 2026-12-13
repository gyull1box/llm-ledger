BEGIN;

ALTER TABLE user_credits ADD COLUMN IF NOT EXISTS initial_credits bigint;

UPDATE user_credits AS account
SET initial_credits = account.balance_credits + COALESCE((
    SELECT sum(ledger.charged_credits)
    FROM settlement_ledger AS ledger WHERE ledger.user_id = account.user_id
), 0)
WHERE account.initial_credits IS NULL;

ALTER TABLE user_credits ALTER COLUMN initial_credits SET NOT NULL;
ALTER TABLE user_credits DROP CONSTRAINT IF EXISTS user_credits_initial_credits_check;
ALTER TABLE user_credits ADD CONSTRAINT user_credits_initial_credits_check CHECK (initial_credits >= 0);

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

COMMIT;
