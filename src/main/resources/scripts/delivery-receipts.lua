-- KEYS: request journal, hold lease, delivery receipts, hold expirations.
-- ARGV: operation, owner, request UUID, then operation-specific arguments.
if redis.call('HGET', KEYS[1], 'user') ~= ARGV[2]
        or redis.call('HGET', KEYS[1], 'state') ~= 'HELD' then
    return -1
end
local remaining = redis.call('PTTL', KEYS[2])
if remaining <= 0 then
    return -1
end
local time = redis.call('TIME')
local now = time[1] * 1000 + math.floor(time[2] / 1000)
local untilAt = tonumber(redis.call('HGET', KEYS[1], 'ack_until') or '0')
if untilAt > 0 and now >= untilAt then
    return -1
end
local function close(delay)
    if untilAt == 0 then
        untilAt = now + math.min(remaining, delay)
        redis.call('HSET', KEYS[1], 'ack_until', untilAt)
        redis.call('ZADD', KEYS[4], untilAt, ARGV[3])
    end
end
if ARGV[1] == 'close' then
    redis.call('HSET', KEYS[1], 'ack_mode', '1')
    close(tonumber(ARGV[4]))
    return 1
end
local issued = tonumber(redis.call('HGET', KEYS[3], 'issued') or '0')
local confirmed = tonumber(redis.call('HGET', KEYS[3], 'confirmed') or '0')

if ARGV[1] == 'issue' then
    if untilAt > 0 or redis.call('HEXISTS', KEYS[3], 'final') == 1 then
        return -1
    end
    if issued - confirmed >= tonumber(ARGV[5]) then
        return 0
    end
    local next = issued + 1
    redis.call('HSET', KEYS[3], 'issued', next, 'digest:' .. next, ARGV[4],
        'usage:' .. next, ARGV[7])
    redis.call('HSET', KEYS[1], 'ack_mode', '1')
    if ARGV[6] == 'true' then
        redis.call('HSET', KEYS[3], 'final', next)
        close(tonumber(ARGV[8]))
    end
    redis.call('PEXPIRE', KEYS[3], remaining)
    return next
end

local sequence = tonumber(ARGV[4])
if not sequence or sequence < 1 or sequence > issued
        or redis.call('HGET', KEYS[3], 'digest:' .. sequence) ~= ARGV[5] then
    return -2
end
if sequence <= confirmed then
    return 0
end

-- Preserve the confirmed snapshot past the lease for the existing expiry recovery.
local snapshot = redis.call('HGET', KEYS[3], 'usage:' .. sequence)
redis.call('HSET', KEYS[1], 'ack_checkpoint', snapshot)
redis.call('HSET', KEYS[3], 'confirmed', sequence)
for index = confirmed + 1, sequence do
    redis.call('HDEL', KEYS[3], 'usage:' .. index)
end
if redis.call('HGET', KEYS[3], 'final') == ARGV[4] then
    redis.call('HSET', KEYS[1], 'ack_final', '1')
    redis.call('ZADD', KEYS[4], now, ARGV[3])
    return 2
end
return 1
