-- KEYS: ready (List), legacy processing (List), deadlines (ZSet),
-- owners (Hash), attempts (Hash), dead (List), [stock, buyers].
-- ARGV: operation, lease token, [message, userId].
redis.replicate_commands()
local ready, legacy, deadlines, owners, attempts, dead = unpack(KEYS)
local op, token, message = unpack(ARGV)
local limit = 3
local leaseMs = 30000

local function clockMs()
    local now = redis.call('TIME')
    return tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)
end

local function finish(status)
    if status == 'DEAD' then
        redis.call('RPUSH', dead, message)
    end
    redis.call('ZREM', deadlines, message)
    redis.call('HDEL', owners, message)
    redis.call('HDEL', attempts, message)
    return status
end

if op == 'CLAIM' then
    local now = clockMs()
    -- Prioritize expired leases and due retries, even when the ready list is busy.
    message = redis.call('ZRANGEBYSCORE', deadlines, '-inf', now, 'LIMIT', 0, 1)[1]
    if not message then
        -- Drain the previous consumer's processing list before new work.
        message = redis.call('RPOP', legacy) or redis.call('LPOP', ready)
        if not message then return nil end
        -- An exact duplicate cannot supersede a live lease or a scheduled retry.
        if redis.call('ZSCORE', deadlines, message) then return nil end
    end
    if redis.call('HINCRBY', attempts, message, 1) > limit then
        finish('DEAD')
        return nil
    end
    redis.call('HSET', owners, message, token)
    redis.call('ZADD', deadlines, now + leaseMs, message)
    return message
end

-- A late worker can neither acknowledge another worker's delivery nor undo its reservation.
if redis.call('HGET', owners, message) ~= token then return 'STALE' end

if op == 'RETRY' then
    local count = tonumber(redis.call('HGET', attempts, message))
    if count >= limit then return finish('DEAD') end
    redis.call('ZADD', deadlines, clockMs() + 1000 * 2 ^ (count - 1), message)
    redis.call('HDEL', owners, message)
    return 'RETRY'
elseif op == 'SOLD_OUT' then
    -- MySQL rejected the conditional decrement. Do not reissue fictitious stock.
    local stock = tonumber(redis.call('GET', KEYS[7]))
    if stock and stock > 0 then redis.call('DECRBY', KEYS[7], stock) end
    redis.call('SREM', KEYS[8], ARGV[4])
elseif op ~= 'ACK' and op ~= 'DEAD' then
    return redis.error_reply('Unknown voucher order operation')
end
return finish(op)
