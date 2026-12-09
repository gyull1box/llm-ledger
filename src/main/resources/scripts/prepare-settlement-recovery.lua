-- KEYS: dead-letter stream. ARGV: recovery consumer group.
local result = redis.pcall('XGROUP', 'CREATE', KEYS[1], ARGV[1], '0-0', 'MKSTREAM')
if type(result) == 'table' and result.err then
    if not string.find(result.err, 'BUSYGROUP', 1, true) then
        return result
    end
end
return 1

