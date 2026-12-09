-- Keep a short-lived replay marker after PostgreSQL commits the permanent request UUID.
redis.call('ZREM', KEYS[1], ARGV[1])
redis.call('EXPIRE', KEYS[2], 86400)
return 1
