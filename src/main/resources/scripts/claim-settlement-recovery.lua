-- KEYS: dead-letter stream. ARGV: group, consumer, minimum idle milliseconds, cursor, batch size.
-- Return a JSON envelope so Redis Stream records arrive as strings through the reactive script API.
local result = redis.call('XAUTOCLAIM', KEYS[1], ARGV[1], ARGV[2], ARGV[3], ARGV[4], 'COUNT', ARGV[5])
return cjson.encode({result[1], result[2]})
