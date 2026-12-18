local function account(key, used, cap)
    local values = redis.call('HMGET', key, 'used', 'cap')
    if not values[1] then
        redis.call('HSET', key, 'used', used, 'cap', cap, 'revision', -1)
        return tonumber(used), tonumber(cap)
    end
    return tonumber(values[1]), math.min(tonumber(values[2]), tonumber(cap))
end

local id = ARGV[1]
if redis.call('HEXISTS', KEYS[3], id) == 1 then
    return 1
end
local estimate = tonumber(ARGV[2])
local userUsed, userCap = account(KEYS[1], ARGV[3], ARGV[4])
local keyUsed, keyCap = account(KEYS[2], ARGV[5], ARGV[6])
if userUsed + estimate > userCap or keyUsed + estimate > keyCap then
    return 0
end
redis.call('HINCRBY', KEYS[1], 'used', estimate)
redis.call('HINCRBY', KEYS[2], 'used', estimate)
redis.call('HSET', KEYS[3], id, ARGV[7])
redis.call('ZADD', KEYS[4], ARGV[8], id)
return 1
