-- Atomic daily-limit check-and-increment.
-- KEYS[1] = limit:{wallet_id}:{yyyyMMdd}   ARGV[1] = amount (1/10,000 ILS units)
-- ARGV[2] = limit (units)                   ARGV[3] = ttl seconds
-- Returns the new counter value, or -1 when the limit would be exceeded (nothing is written).
local used = tonumber(redis.call('GET', KEYS[1]) or '0')
local amount = tonumber(ARGV[1])
local limit = tonumber(ARGV[2])
if used + amount > limit then
    return -1
end
local updated = redis.call('INCRBY', KEYS[1], amount)
if redis.call('TTL', KEYS[1]) < 0 then
    redis.call('EXPIRE', KEYS[1], tonumber(ARGV[3]))
end
return updated
