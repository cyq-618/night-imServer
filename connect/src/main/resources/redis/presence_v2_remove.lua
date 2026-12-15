-- V2 删除：仅当前持有者可以 HDEL 自己的设备 Field，不删除整个成员 Key。
-- KEYS[1] = nightim:presence:v2:<tenant>:<member>
-- ARGV = device, node, connection
local key = KEYS[1]
local device = ARGV[1]
local node = ARGV[2]
local conn = ARGV[3]

local R_APPLIED = 0
local R_MISSING = 3
local R_CORRUPT = 4
local R_OWNER_MISMATCH = 5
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

if blank(device) or blank(node) or blank(conn) then
  return R_INVALID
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

redis.call('HDEL', key, device)
return R_APPLIED
