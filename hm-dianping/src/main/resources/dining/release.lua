local items = redis.call('hgetall', KEYS[1])
for i = 1, #items, 2 do
    local left = redis.call('hincrby', KEYS[2], items[i], -tonumber(items[i+1]))
    if left <= 0 then redis.call('hdel', KEYS[2], items[i]) end
end
return redis.call('del', KEYS[1])
