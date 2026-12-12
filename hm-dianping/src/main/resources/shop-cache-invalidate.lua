-- Evict the value and fence off in-flight fills before notifying other JVMs.
redis.call('DEL', KEYS[1], KEYS[2])
return redis.call('PUBLISH', ARGV[1], KEYS[1])
