-- KEYS[1]: reservation by order; KEYS[2]: total outstanding holds by SKU.
-- Each triplet contains sku, quantity and the locked MySQL stock snapshot.
if redis.call('exists', KEYS[1]) == 1 then return 1 end
for i = 1, #ARGV, 3 do
    local held = tonumber(redis.call('hget', KEYS[2], ARGV[i]) or '0')
    if tonumber(ARGV[i+2]) - held < tonumber(ARGV[i+1]) then return 0 end
end
for i = 1, #ARGV, 3 do
    redis.call('hincrby', KEYS[2], ARGV[i], ARGV[i+1])
    redis.call('hset', KEYS[1], ARGV[i], ARGV[i+1])
end
return 1
