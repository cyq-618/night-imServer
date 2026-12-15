-- V2 续期：校验持有者与有效期，通过才更新 expire_at 并刷新整 Key TTL；不新建、不抢占。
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
local R_MISSING = 3
local R_CORRUPT = 4
local R_OWNER_MISMATCH = 5
local R_EXPIRED = 6
local R_NOT_NEWER = 7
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
if keyType == 'none' then
  return R_MISSING
end
if keyType ~= 'hash' then
  return R_WRONG_TYPE
end

local raw = redis.call('HGET', key, device)
if not raw then
  return R_MISSING
end
local old = decode(raw)
if old == nil then
  return R_CORRUPT
end
if old.connection_id ~= conn or old.node_id ~= node then
  return R_OWNER_MISMATCH
end
if old.expire_at <= nowMs then
  return R_EXPIRED
end
if newExpiry <= old.expire_at then
  return R_NOT_NEWER
end

redis.call('HSET', key, device, encode(node, conn, newExpiry))
redis.call('PEXPIRE', key, ttlMs)
return R_APPLIED
