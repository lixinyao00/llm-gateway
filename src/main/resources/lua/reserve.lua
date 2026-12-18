local function account(key, used, cap, revision)
    local values = redis.call('HMGET', key, 'used', 'cap', 'revision')
    if not values[1] then
        redis.call('HSET', key, 'used', used, 'cap', cap, 'revision', revision)
        return tonumber(used), tonumber(cap)
    end
    -- A fresh committed snapshot repairs a missed post-commit raise. An older
    -- snapshot cannot overwrite the cap that fenced a pending SQL decrease.
    local incoming = tonumber(revision)
    local current = tonumber(values[3])
    if incoming > current or (incoming == current and tonumber(cap) ~= tonumber(values[2])) then
        redis.call('HSET', key, 'cap', cap, 'revision', revision)
        redis.call('HDEL', key, 'change')
        return tonumber(values[1]), tonumber(cap)
    end
    return tonumber(values[1]), math.min(tonumber(values[2]), tonumber(cap))
end

local id = ARGV[1]
if redis.call('HEXISTS', KEYS[3], id) == 1 then
    return 1
end
local estimate = tonumber(ARGV[2])
local userUsed, userCap = account(KEYS[1], ARGV[3], ARGV[4], ARGV[5])
local keyUsed, keyCap = account(KEYS[2], ARGV[6], ARGV[7], ARGV[8])
if userUsed + estimate > userCap or keyUsed + estimate > keyCap then
    return 0
end
redis.call('HINCRBY', KEYS[1], 'used', estimate)
redis.call('HINCRBY', KEYS[2], 'used', estimate)
redis.call('HSET', KEYS[3], id, ARGV[9])
redis.call('ZADD', KEYS[4], ARGV[10], id)
return 1
