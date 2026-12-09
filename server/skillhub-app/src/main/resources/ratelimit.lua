-- Sliding window rate limiter Lua script
-- KEYS[1]: Redis key for the rate limit bucket
-- ARGV[1]: window size in milliseconds
-- ARGV[2]: max requests allowed
-- ARGV[3]: unique member for this request across application nodes

local key = KEYS[1]
local time = redis.call('TIME')
local now = time[1] * 1000 + math.floor(time[2] / 1000)
local window = tonumber(ARGV[1])
local limit = tonumber(ARGV[2])

-- Remove old entries outside the window
redis.call('ZREMRANGEBYSCORE', key, 0, now - window)

-- Count current requests in window
local current = redis.call('ZCARD', key)

if current < limit then
    -- Add current request
    redis.call('ZADD', key, now, ARGV[3])
    redis.call('EXPIRE', key, math.ceil(window / 1000))
    return 1
else
    return 0
end
