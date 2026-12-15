-- V2 注册：写入成员 Hash 的设备 JSON 并刷新整 Key TTL；过期 Field 在注册时有界清理。
-- KEYS[1] = nightim:presence:v2:<tenant>:<member>
-- ARGV = device, node, connection, eventMs, nowMs, ttlMs, fieldHardLimit
local key = KEYS[1]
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

-- 仅清理本成员 Hash 内过期或损坏的 Field；HLEN 超过保护上限时不遍历，交由人工专项修复。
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

local typeReply = redis.call('TYPE', key)
local keyType = typeReply['ok']
if keyType ~= 'none' and keyType ~= 'hash' then
  return R_WRONG_TYPE
end

local length = pruneExpired(key, nowMs, hardLimit)
local exists = redis.call('HEXISTS', key, device) == 1
if not exists and length >= hardLimit then
  return R_AT_CAPACITY
end

redis.call('HSET', key, device, encode(node, conn, newExpiry))
redis.call('PEXPIRE', key, ttlMs)
return R_APPLIED
