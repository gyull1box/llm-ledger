-- Mark every committed request for replay protection after removing it from the outbox.
redis.call('ZREM', KEYS[1], unpack(ARGV))
for i = 2, #KEYS do
    redis.call('EXPIRE', KEYS[i], 86400)
end
return 1
