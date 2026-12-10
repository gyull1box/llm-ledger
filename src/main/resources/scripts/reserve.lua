-- KEYS: balance, request journal, hold lease, deadlines, balance revision, optional quote and quote claim.
-- ARGV: user, request hash, reserve amount, initial balance, attempt ID, request ID, optimization status, original tokens, saved tokens.
if redis.call('EXISTS', KEYS[2]) == 1 then
    if redis.call('HGET', KEYS[2], 'user') == ARGV[1]
        and redis.call('HGET', KEYS[2], 'hash') == ARGV[2] then
        if redis.call('HGET', KEYS[2], 'attempt') == ARGV[5]
            and redis.call('HGET', KEYS[2], 'state') == 'HELD' then
            return 1
        end
        return 0
    end
    return -2
end

local balance = redis.call('GET', KEYS[1]) or ARGV[4]
if tonumber(balance) < tonumber(ARGV[3]) then
    return -1
end

if ARGV[10] then
    if redis.call('EXISTS', KEYS[6]) == 0 then
        return -3
    end
    if redis.call('EXISTS', KEYS[7]) == 1 then
        return -4
    end
end
redis.call('SETNX', KEYS[1], balance)
redis.call('INCR', KEYS[5])
redis.call('DECRBY', KEYS[1], ARGV[3])
redis.call('HSET', KEYS[2], 'user', ARGV[1], 'hash', ARGV[2], 'reserved', ARGV[3],
    'attempt', ARGV[5], 'state', 'HELD', 'optimization', ARGV[7],
    'original_estimated_tokens', ARGV[8], 'saved_tokens', ARGV[9])
if ARGV[10] then
    redis.call('SET', KEYS[7], ARGV[6], 'EX', 600)
    redis.call('HSET', KEYS[2], 'quote_id', ARGV[10])
end
local time = redis.call('TIME')
local now = time[1] * 1000 + math.floor(time[2] / 1000)
redis.call('SET', KEYS[3], ARGV[5])
redis.call('EXPIRE', KEYS[3], 600)
redis.call('ZADD', KEYS[4], now + 600000, ARGV[6])
return 1
