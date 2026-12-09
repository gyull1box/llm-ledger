-- KEYS: request journal, hold lease.
-- ARGV: same settlement snapshot as settle.lua, with partial usage only.
if redis.call('HGET', KEYS[1], 'state') ~= 'HELD' or redis.call('EXISTS', KEYS[2]) == 0 then
    return 0
end
redis.call('HSET', KEYS[1], 'checkpoint', cjson.encode(ARGV))
return 1