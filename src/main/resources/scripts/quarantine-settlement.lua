-- KEYS: outbox, request journal, dead-letter stream. ARGV: request UUID.
if not redis.call('ZSCORE', KEYS[1], ARGV[1]) then
    return 0
end
if redis.call('HGET', KEYS[2], 'state') ~= 'SETTLED' then
    return redis.error_reply('Settlement journal is missing or incomplete')
end

local fields = redis.call('HGETALL', KEYS[2])
redis.call('XADD', KEYS[3], '*', 'request_id', ARGV[1], unpack(fields))
redis.call('ZREM', KEYS[1], ARGV[1])
return 1

