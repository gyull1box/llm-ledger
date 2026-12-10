-- KEYS: balance, request journal, outbox, hold lease, deadlines, legacy deadlines, balance revision.
-- ARGV: request UUID, charged credits, tokens, outcome, source, policy, model, rate, expiry recovery.
-- Optional model charge: requested model, executed model, provider, three prices, saved credits.
local state = redis.call('HGET', KEYS[2], 'state')
if state == 'SETTLED' then
    return 0
end
if state ~= 'HELD' or redis.call('EXISTS', KEYS[1]) == 0 then
    return -1
end
local time = redis.call('TIME')
local readyAt = time[1] * 1000 + math.floor(time[2] / 1000)
local ackMode = redis.call('HGET', KEYS[2], 'ack_mode') == '1'
local expiry = ARGV[9] == 'true'
local ackFinal = redis.call('HGET', KEYS[2], 'ack_final') == '1'
local ackUntil = tonumber(redis.call('HGET', KEYS[2], 'ack_until') or '0')
if expiry and not ackFinal and redis.call('EXISTS', KEYS[4]) == 1 and (not ackMode or ackUntil == 0 or readyAt < ackUntil) then
    return 0
end
if ackMode and not expiry then
    return 0
end

local settlement = ARGV
if expiry then
    local checkpoint = redis.call('HGET', KEYS[2], ackMode and 'ack_checkpoint' or 'checkpoint')
    if checkpoint then
        local partial = cjson.decode(checkpoint)
        if tonumber(partial[2]) > 0 or tonumber(partial[3]) > 0
                or ackFinal then
            settlement = partial
        end
    end
end
local reserved = tonumber(redis.call('HGET', KEYS[2], 'reserved'))
local charged = tonumber(settlement[2])
if charged < 0 or charged > reserved then
    return -2
end

redis.call('INCR', KEYS[7])
redis.call('INCRBY', KEYS[1], string.format('%.0f', reserved - charged))
redis.call('HSET', KEYS[2], 'state', 'SETTLED', 'charged', settlement[2], 'tokens', settlement[3],
    'outcome', settlement[4], 'source', settlement[5], 'policy', settlement[6], 'model', settlement[7], 'rate', settlement[8])
if settlement[10] then
    redis.call('HSET', KEYS[2], 'requested_model', settlement[10], 'executed_model', settlement[11],
        'provider', settlement[12], 'input_unit_price', settlement[13], 'output_unit_price', settlement[14],
        'cached_input_unit_price', settlement[15], 'saved_credits', settlement[16])
end
redis.call('HDEL', KEYS[2], 'checkpoint', 'ack_checkpoint', 'ack_mode', 'ack_until', 'ack_final')
redis.call('ZADD', KEYS[3], readyAt, settlement[1])
redis.call('DEL', KEYS[4], 'billing:receipts:' .. settlement[1])
local quote = redis.call('HGET', KEYS[2], 'quote_id')
if quote then
    redis.call('DEL', 'quote:' .. quote, 'quote:claim:' .. quote)
end
redis.call('ZREM', KEYS[5], settlement[1])
redis.call('ZREM', KEYS[6], settlement[1])
return 1
