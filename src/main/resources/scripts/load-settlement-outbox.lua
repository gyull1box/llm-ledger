-- KEYS: settlement outbox. ARGV: journal key prefix and maximum batch size.
local time = redis.call('TIME')
local now = time[1] * 1000 + math.floor(time[2] / 1000)
local ids = redis.call('ZRANGEBYSCORE', KEYS[1], 0, now, 'LIMIT', 0, ARGV[2])
local batch = {}
for _, id in ipairs(ids) do
    local fields = redis.pcall('HGETALL', ARGV[1] .. id)
    if fields.err then
        batch[#batch + 1] = {id, false}
    else
        batch[#batch + 1] = {id, fields}
    end
end
return cjson.encode(batch)
