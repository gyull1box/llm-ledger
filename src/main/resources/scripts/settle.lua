-- KEYS: balance, request journal, outbox, hold lease, deadlines.
-- ARGV: request UUID, charged credits, tokens, outcome, source, policy, model, rate, expiry recovery.
-- Optional model charge: requested model, executed model, provider, three prices, saved credits.
local state = redis.call('HGET', KEYS[2], 'state')
if state == 'SETTLED' then
    return 0
end
if state ~= 'HELD' or redis.call('EXISTS', KEYS[1]) == 0 then
    return -1
end
if ARGV[9] == 'true' and redis.call('EXISTS', KEYS[4]) == 1 then
    return 0
end

local reserved = tonumber(redis.call('HGET', KEYS[2], 'reserved'))
local charged = tonumber(ARGV[2])
if charged < 0 or charged > reserved then
    return -2
end

local time = redis.call('TIME')
local readyAt = time[1] * 1000 + math.floor(time[2] / 1000)
redis.call('INCRBY', KEYS[1], string.format('%.0f', reserved - charged))
redis.call('HSET', KEYS[2], 'state', 'SETTLED', 'charged', ARGV[2], 'tokens', ARGV[3],
    'outcome', ARGV[4], 'source', ARGV[5], 'policy', ARGV[6], 'model', ARGV[7], 'rate', ARGV[8])
if ARGV[10] then
    redis.call('HSET', KEYS[2], 'requested_model', ARGV[10], 'executed_model', ARGV[11],
        'provider', ARGV[12], 'input_unit_price', ARGV[13], 'output_unit_price', ARGV[14],
        'cached_input_unit_price', ARGV[15], 'saved_credits', ARGV[16])
end
redis.call('ZADD', KEYS[3], readyAt, ARGV[1])
redis.call('DEL', KEYS[4])
local quote = redis.call('HGET', KEYS[2], 'quote_id')
if quote then
    redis.call('DEL', 'quote:' .. quote, 'quote:claim:' .. quote)
end
redis.call('ZREM', KEYS[5], ARGV[1])
return 1
