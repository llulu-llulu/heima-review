-- The last key is the shared SKU totals hash. Earlier keys are settled order holds.
local totals = KEYS[#KEYS]
local removed = 0
for n = 1, #KEYS - 1 do
    local items = redis.call('hgetall', KEYS[n])
    for i = 1, #items, 2 do
        local left = redis.call('hincrby', totals, items[i], -tonumber(items[i+1]))
        if left <= 0 then redis.call('hdel', totals, items[i]) end
    end
    removed = removed + redis.call('del', KEYS[n])
end
return removed
