local id = ARGV[1]
local reserved = redis.call('HGET', KEYS[3], id)
if not reserved then
    return tonumber(redis.call('GET', KEYS[7]) or '-1')
end
local estimate = cjson.decode(reserved).costMicros
local event = cjson.decode(ARGV[2])
local user = redis.call('HMGET', KEYS[1], 'used', 'cap')
local key = redis.call('HMGET', KEYS[2], 'used', 'cap')
local available = estimate + math.min(tonumber(user[2]) - tonumber(user[1]),
                                      tonumber(key[2]) - tonumber(key[1]))
local charge = math.max(0, math.min(event.costMicros, available))
if charge < event.costMicros then
    event.errorMsg = 'Actual usage exceeds available quota'
    event.httpStatus = 429
end
event.costMicros = charge
redis.call('HINCRBY', KEYS[1], 'used', charge - estimate)
redis.call('HINCRBY', KEYS[2], 'used', charge - estimate)
redis.call('HSET', KEYS[5], id, cjson.encode(event))
redis.call('ZADD', KEYS[6], ARGV[3], id)
redis.call('HDEL', KEYS[3], id)
redis.call('ZREM', KEYS[4], id)
redis.call('SET', KEYS[7], charge, 'EX', 600)
return charge
