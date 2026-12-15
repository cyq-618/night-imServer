-- DUAL_V2 注册：V2 为权威（全部查询按 V2），先写 V2 再写 V1 镜像；V2 达到物理上限时不写任何一份。
-- KEYS[1] = V2 成员 Hash Key, KEYS[2] = V1 单设备 Key
-- ARGV = device, node, connection, eventMs, nowMs, ttlMs, fieldHardLimit
local v2 = KEYS[1]
local v1 = KEYS[2]
local device = ARGV[1]
local node = ARGV[2]
local conn = ARGV[3]
local eventMs = tonumber(ARGV[4])
local nowMs = tonumber(ARGV[5])
local ttlMs = tonumber(ARGV[6])
local hardLimit = tonumber(ARGV[7])

local R_APPLIED = 0
local R_STALE = 1
local R_AT_CAPACITY = 2
local R_WRONG_TYPE = 8
local R_MIRROR_FAILED = 9
local R_INVALID = 11

local function blank(value)
  return value == nil or value == ''
end

local function decode(raw)
  if type(raw) ~= 'string' then
    return nil
  end
  local ok, value = pcall(cjson.decode, raw)
  if not ok or type(value) ~= 'table' then
    return nil
  end
  if type(value.node_id) ~= 'string' or value.node_id == '' then
    return nil
  end
  if type(value.connection_id) ~= 'string' or value.connection_id == '' then
    return nil
  end
  if type(value.expire_at) ~= 'number' then
    return nil
  end
  return value
end

local function encode(nodeId, connectionId, expireAt)
  return cjson.encode({
    node_id = nodeId,
    connection_id = connectionId,
    expire_at = expireAt
  })
end

local function pruneExpired(target, currentMs, limit)
  local length = redis.call('HLEN', target)
  if length == 0 or length > limit then
    return length
  end
  local all = redis.call('HGETALL', target)
  local index = 1
  while index <= #all do
    local field = all[index]
    local value = decode(all[index + 1])
    if value == nil or value.expire_at <= currentMs then
      redis.call('HDEL', target, field)
    end
    index = index + 2
  end
  return redis.call('HLEN', target)
end

if blank(device) or blank(node) or blank(conn) or eventMs == nil or nowMs == nil
    or ttlMs == nil or hardLimit == nil or ttlMs <= 0 or hardLimit <= 0 then
  return R_INVALID
end

local newExpiry = eventMs + ttlMs
if newExpiry <= nowMs then
  return R_STALE
end

local t1 = redis.call('TYPE', v2)['ok']
if t1 ~= 'none' and t1 ~= 'hash' then
  return R_WRONG_TYPE
end
local length = pruneExpired(v2, nowMs, hardLimit)
local exists = redis.call('HEXISTS', v2, device) == 1
if not exists and length >= hardLimit then
  return R_AT_CAPACITY
end
redis.call('HSET', v2, device, encode(node, conn, newExpiry))
redis.call('PEXPIRE', v2, ttlMs)

local t2 = redis.call('TYPE', v1)['ok']
if t2 ~= 'none' and t2 ~= 'hash' then
  return R_MIRROR_FAILED
end
redis.call('HSET', v1,
    'node_id', node,
    'connection_id', conn,
    'expire_at', string.format('%.0f', newExpiry))
redis.call('PEXPIRE', v1, ttlMs)
return R_APPLIED
