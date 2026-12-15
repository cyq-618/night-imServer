-- DUAL_V2 删除：以 V2 权威持有者为前提 HDEL V2 Field；V1 仅在同一 connection_id + node_id 时删除。
-- KEYS[1] = V2 成员 Hash Key, KEYS[2] = V1 单设备 Key
-- ARGV = device, node, connection
local v2 = KEYS[1]
local v1 = KEYS[2]
local device = ARGV[1]
local node = ARGV[2]
local conn = ARGV[3]

local R_APPLIED = 0
local R_MISSING = 3
local R_CORRUPT = 4
local R_OWNER_MISMATCH = 5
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

if blank(device) or blank(node) or blank(conn) then
  return R_INVALID
end

local t1 = redis.call('TYPE', v2)['ok']
if t1 == 'none' then
  return R_MISSING
end
if t1 ~= 'hash' then
  return R_WRONG_TYPE
end

local raw = redis.call('HGET', v2, device)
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

redis.call('HDEL', v2, device)

local mirrorStatus = R_APPLIED
local t2 = redis.call('TYPE', v1)['ok']
if t2 == 'hash' then
  local oldConn = redis.call('HGET', v1, 'connection_id')
  local oldNode = redis.call('HGET', v1, 'node_id')
  local oldExpiry = tonumber(redis.call('HGET', v1, 'expire_at'))
  if oldConn == false or blank(oldNode) or oldExpiry == nil then
    mirrorStatus = R_MIRROR_FAILED
  elseif oldConn == conn and oldNode == node then
    redis.call('DEL', v1)
  end
elseif t2 ~= 'none' then
  mirrorStatus = R_MIRROR_FAILED
end
return mirrorStatus
