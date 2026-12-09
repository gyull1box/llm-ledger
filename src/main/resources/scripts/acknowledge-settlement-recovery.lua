-- KEYS: dead-letter stream, request journal. ARGV: group and stream record ID.
local acknowledged = redis.call('XACK', KEYS[1], ARGV[1], ARGV[2])
if acknowledged == 1 then
    redis.call('XDEL', KEYS[1], ARGV[2])
    redis.call('EXPIRE', KEYS[2], 86400)
end
return acknowledged

