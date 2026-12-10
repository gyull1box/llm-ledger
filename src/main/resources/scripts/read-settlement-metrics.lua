-- KEYS: settlement outbox, dead-letter stream.
local time = redis.call('TIME')
local now = time[1] * 1000 + math.floor(time[2] / 1000)
local nextReady = redis.call('ZRANGE', KEYS[1], 0, 0, 'WITHSCORES')
local firstDead = redis.call('XRANGE', KEYS[2], '-', '+', 'COUNT', 1)
local oldestDead = now
if #firstDead > 0 then
    oldestDead = tonumber(string.match(firstDead[1][1], '^%d+'))
end
return cjson.encode({
    outbox = redis.call('ZCARD', KEYS[1]),
    deadLetters = redis.call('XLEN', KEYS[2]),
    readyDelayMillis = math.max(0, now - (tonumber(nextReady[2]) or now)),
    deadLetterAgeMillis = math.max(0, now - oldestDead)
})
