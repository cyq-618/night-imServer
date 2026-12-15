-- DUAL_V1 续期：以 V1 为权威校验持有者与有效期，成功才更新 V1 并补写/修复 V2 同设备 Field。
-- KEYS[1] = V1 单设备 Key, KEYS[2] = V2 成员 Hash Key
-- ARGV = device, node, connection, eventMs, nowMs, ttlMs, fieldHardLimit
local v1 = KEYS[1]
local v2 = KEYS[2]
local device = ARGV[1]
local node = ARGV[2]
local conn = ARGV[3]
local eventMs = tonumber(ARGV[4])
local nowMs = tonumber(ARGV[5])
local ttlMs = tonumber(ARGV[6])
local hardLimit = tonumber(ARGV[7])

local R_APPLIED = 0
local R_STALE = 1
local R_MISSING = 3
local R_CORRUPT = 4
local R_OWNER_MISMATCH = 5
local R_EXPIRED = 6
local R_NOT_NEWER = 7
local R_WRONG_TYPE = 8
local R_MIRROR_FAILED = 9
local R_BACKFILLED = 10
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

local t1 = redis.call('TYPE', v1)['ok']
if t1 == 'none' then
  return R_MISSING
end
if t1 ~= 'hash' then
  return R_WRONG_TYPE
end

local oldConn = redis.call('HGET', v1, 'connection_id')
if not oldConn then
  return R_CORRUPT
end
local oldNode = redis.call('HGET', v1, 'node_id')
local oldExpiry = tonumber(redis.call('HGET', v1, 'expire_at'))
if blank(oldConn) or blank(oldNode) or oldExpiry == nil then
  return R_CORRUPT
end
if oldConn ~= conn or oldNode ~= node then
  return R_OWNER_MISMATCH
end
if oldExpiry <= nowMs then
  return R_EXPIRED
end
if newExpiry <= oldExpiry then
  return R_NOT_NEWER
end

redis.call('HSET', v1,
    'node_id', node,
    'connection_id', conn,
    'expire_at', string.format('%.0f', newExpiry))
redis.call('PEXPIRE', v1, ttlMs)

local t2 = redis.call('TYPE', v2)['ok']
if t2 ~= 'none' and t2 ~= 'hash' then
  return R_MIRROR_FAILED
end
local raw2 = redis.call('HGET', v2, device)
local backfilled = false
if not raw2 then
  local length = pruneExpired(v2, nowMs, hardLimit)
  if length >= hardLimit then
    return R_MIRROR_FAILED
  end
  backfilled = true
end
redis.call('HSET', v2, device, encode(node, conn, newExpiry))
redis.call('PEXPIRE', v2, ttlMs)
if backfilled then
  return R_BACKFILLED
end
return R_APPLIED
