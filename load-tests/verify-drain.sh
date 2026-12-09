#!/usr/bin/env bash
set -euo pipefail

summary=${1:?Usage: bash load-tests/verify-drain.sh <k6-cache-summary.log>}
started=${DRAIN_STARTED_MS:-$(date +%s%3N)}
timeout=${DRAIN_TIMEOUT_SECONDS:-120}
for id in "${RACE_USER_ID:-}" "${NO_CACHE_USER_ID:-}" "${WARM_CACHE_USER_ID:-}"; do
    [[ $id =~ ^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$ ]] || {
        echo 'Seed all three benchmark accounts before verifying the ledger.' >&2
        exit 1
    }
done
if [[ $RACE_USER_ID == "$NO_CACHE_USER_ID" || $RACE_USER_ID == "$WARM_CACHE_USER_ID" || $NO_CACHE_USER_ID == "$WARM_CACHE_USER_ID" ]]; then
    echo 'Benchmark accounts must be distinct.' >&2
    exit 1
fi
cold=$(sed -nE 's/^no_cache: ([0-9]+) requests,.*/\1/p' "$summary")
warm=$(sed -nE 's/^warm_cache: ([0-9]+) requests,.*/\1/p' "$summary")
if [[ ! $cold =~ ^[1-9][0-9]*$ || ! $warm =~ ^[1-9][0-9]*$
    || ! $started =~ ^[1-9][0-9]*$ || ! $timeout =~ ^[1-9][0-9]*$ ]]; then
    echo 'Expected a successful k6 cache summary and integer timing parameters.' >&2
    exit 1
fi
if grep -q 'Measured HTTP requests failed' "$summary"; then
    echo 'Use a cache run that passed its HTTP checks.' >&2
    exit 1
fi
deadline=$((started + timeout * 1000))

redis() {
    docker compose exec -T redis redis-cli --raw "$@" </dev/null
}

first=true
while :; do
    read -r pending dead <<< "$(redis EVAL \
        'return redis.call("ZCARD", KEYS[1]).." "..redis.call("XLEN", KEYS[2])' \
        2 billing:outbox settlement:dlq)"
    [[ $pending =~ ^[0-9]+$ && $dead =~ ^[0-9]+$ ]] || exit 1
    if $first; then
        printf 'outbox_at_first_probe=%s dlq_at_first_probe=%s\n' "$pending" "$dead"
        first=false
    fi
    now=$(date +%s%3N)
    if ((pending == 0 && dead == 0)); then
        drained=$((now - started))
        break
    fi
    if ((now >= deadline)); then
        printf 'Drain timed out with %s pending and %s dead-lettered events\n' "$pending" "$dead" >&2
        exit 1
    fi
    sleep 0.25
done

ledger=$(docker compose exec -T postgres psql -X -A -t -F '|' -v ON_ERROR_STOP=1 \
    -U "${POSTGRES_USER:-gateway}" -d gateway <<SQL
WITH expected(label, user_id, initial, expected_rows) AS (
    VALUES ('race', '$RACE_USER_ID'::uuid, 2403, 1),
           ('no_cache', '$NO_CACHE_USER_ID'::uuid, 50000000, $cold),
           ('warm_cache', '$WARM_CACHE_USER_ID'::uuid, 50000000, $((warm + 1)))
)
SELECT expected.label, count(entry.idempotency_key), expected.expected_rows,
       account.balance_credits, expected.initial - coalesce(sum(entry.charged_credits), 0)
FROM expected
JOIN user_credits account USING (user_id)
LEFT JOIN settlement_ledger entry USING (user_id)
GROUP BY expected.label, expected.expected_rows, expected.initial, account.balance_credits
ORDER BY expected.label;
SQL
)
rows=0
while IFS='|' read -r label actual expected balance computed; do
    case "$label" in
        race) user=$RACE_USER_ID ;;
        no_cache) user=$NO_CACHE_USER_ID ;;
        warm_cache) user=$WARM_CACHE_USER_ID ;;
        *) exit 1 ;;
    esac
    live=$(redis GET "user:credit:$user")
    if [[ $actual != "$expected" || $balance != "$computed" || $balance != "$live" ]]; then
        printf 'Ledger or balance mismatch for %s\n' "$label" >&2
        exit 1
    fi
    printf '%s: ledger_rows=%s, wallet_and_ledger_match=true\n' "$label" "$actual"
    rows=$((rows + 1))
done <<< "$ledger"
[[ $rows == 3 ]] || exit 1
printf 'drain_elapsed_ms=%s outbox_remaining=0 dlq_remaining=0\n' "$drained"
