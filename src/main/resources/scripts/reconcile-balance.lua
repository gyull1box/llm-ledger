-- KEYS: balance, revision, current deadlines, legacy deadlines, outbox, dead letters.
-- With no arguments, capture the state before reading PostgreSQL.
local balance = redis.call('GET', KEYS[1])
local revision = redis.call('GET', KEYS[2]) or '0'
local idle = redis.call('ZCARD', KEYS[3]) == 0 and redis.call('ZCARD', KEYS[4]) == 0
    and redis.call('ZCARD', KEYS[5]) == 0 and redis.call('XLEN', KEYS[6]) == 0
if not ARGV[1] then
    return cjson.encode({balance or cjson.null, revision, idle})
end
if not idle or revision ~= ARGV[1] or (balance or '') ~= ARGV[2] then
    return 'SKIPPED'
end
redis.call('INCR', KEYS[2])
redis.call('SET', KEYS[1], ARGV[3])
return 'APPLIED'
