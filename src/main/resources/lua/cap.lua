local key = KEYS[1]
local mode = ARGV[1]
local values = redis.call('HMGET', key, 'used', 'revision', 'change')
local used = tonumber(values[1] or ARGV[2])
local limit = tonumber(ARGV[3])
local revision = tonumber(ARGV[4])
if mode == 'rollback' then
    if values[3] == ARGV[5] then
        redis.call('HSET', key, 'cap', limit, 'revision', revision)
        redis.call('HDEL', key, 'change')
    end
    return 1
end
if values[2] and tonumber(values[2]) > revision then
    return 1
end
if used > limit then
    return 0
end
redis.call('HSET', key, 'used', used, 'cap', limit, 'revision', revision, 'change', ARGV[5])
return 1
