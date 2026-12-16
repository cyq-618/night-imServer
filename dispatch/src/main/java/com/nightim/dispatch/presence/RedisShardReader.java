package com.nightim.dispatch.presence;

import com.nightim.common.device.DeviceRegistryKey;
import com.nightim.common.presence.PresenceKey;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.dispatch.metrics.PresenceReadMetrics;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/** 单机 Redis 上的 V2 查询。一次只读脚本只返回有数据或出错的成员，所有 key 显式传入。 数据不跨消息缓存。返回成员下标而非 Lua number 类型的长整型成员 ID。 */
public final class RedisShardReader {
  private static final Logger log = LoggerFactory.getLogger(RedisShardReader.class);
  public static final int LIMIT = 100;
  private static final String PATH = "v2_joint";
  // 空片一次 EXISTS 即可返回。异常标为 -1，绝不把读失败当成离线。
  // 过大的 Hash 交还原读取路径，避免在脚本中遍历过量字段。
  private static final DefaultRedisScript<List> READ =
      new DefaultRedisScript<>(
          """
          local out = {#KEYS}
          local hits = redis.call('EXISTS', unpack(KEYS))
          if hits == 0 then return out end
          -- 稀疏分片每十人一组跳过空区间，密集分片直接读。
          for first = 1, #KEYS, 20 do
            local last = math.min(first + 19, #KEYS)
            if hits > 20 or redis.call('EXISTS', unpack(KEYS, first, last)) > 0 then
              for i = first, last, 2 do
                local size = redis.pcall('HLEN', KEYS[i])
                local routes = {}
                local devices = {}
                if type(size) ~= 'number' then
                  routes = -1
                else
                  if size > 128 then return {-1} end
                  if size > 0 then routes = redis.call('HGETALL', KEYS[i]) end
                  devices = redis.pcall('ZREVRANGE', KEYS[i+1], 0, ARGV[1])
                  if devices.err then devices = -1 end
                end
                if routes == -1 or devices == -1 or #routes > 0 or #devices > 0 then
                  out[#out+1] = {(i+1)/2, routes, devices}
                end
              end
            end
          end
          return out
          """,
          List.class);

  private final StringRedisTemplate redis;
  private final int maxOnline;
  private final int maxRegistered;
  private final PresenceReadMetrics metrics;
  private final AtomicLong retryAfter = new AtomicLong();

  public RedisShardReader(
      StringRedisTemplate redis, int maxOnline, int maxRegistered, PresenceReadMetrics metrics) {
    this.redis = redis;
    this.maxOnline = maxOnline;
    this.maxRegistered = maxRegistered;
    this.metrics = metrics;
  }

  /** 只在该分片内使用。未返回的成员有确定的空结果。 */
  public record Snapshot(
      Map<Long, List<PresenceRoute>> online,
      Map<Long, List<String>> devices,
      Set<Long> failed,
      Set<Long> partial,
      Set<Long> deviceErrors) {}

  /** null 表示回退到现有两批读取。读操作可以安全重试，不在此处做任何写入。 */
  public Snapshot read(long tenantId, List<Long> members) {
    if (members.isEmpty()
        || members.size() > LIMIT
        || maxRegistered > 100
        || System.currentTimeMillis() < retryAfter.get()) {
      return null;
    }
    long start = System.nanoTime();
    List<String> keys = new ArrayList<>(members.size() * 2);
    for (long id : members) {
      keys.add(PresenceKey.memberKeyV2(tenantId, id));
      keys.add(DeviceRegistryKey.of(tenantId, id));
    }
    try {
      List<?> rows = redis.execute(READ, keys, Integer.toString(maxRegistered - 1));
      // 超大 Hash 只让当前分片回退，避免单个异常账号拖慢其他群。
      if (rows != null && rows.size() == 1 && Long.valueOf(-1L).equals(rows.get(0))) {
        metrics.routeLookupFailure(PATH, members.size(), System.nanoTime() - start);
        return null;
      }
      if (rows == null || rows.isEmpty() || !Long.valueOf(keys.size()).equals(rows.get(0))) {
        throw new IllegalStateException("invalid shard response");
      }
      long parseStart = System.nanoTime();
      long now = System.currentTimeMillis();
      Map<Long, List<PresenceRoute>> online = new HashMap<>();
      Map<Long, List<String>> devices = new HashMap<>();
      Set<Long> failed = new HashSet<>(), partial = new HashSet<>(), errors = new HashSet<>();
      int last = 0, returned = 0, expired = 0, corrupt = 0, truncated = 0, count = 0;
      for (int i = 1; i < rows.size(); i++) {
        List<?> row = (List<?>) rows.get(i);
        int index = Math.toIntExact((Long) row.get(0));
        if (row.size() != 3 || index <= last || index > members.size()) {
          throw new IllegalStateException("invalid shard index");
        }
        last = index;
        long id = members.get(index - 1);
        if (Long.valueOf(-1L).equals(row.get(1))) {
          failed.add(id);
          continue;
        }
        List<?> fields = (List<?>) row.get(1);
        if (!fields.isEmpty()) {
          Map<String, String> hash = new HashMap<>();
          for (int j = 0; j < fields.size(); j += 2) {
            hash.put((String) fields.get(j), (String) fields.get(j + 1));
          }
          var parsed = PresenceHashParser.parse(tenantId, id, hash, now, maxOnline);
          expired += parsed.expired();
          corrupt += parsed.corrupt();
          if (parsed.truncated()) truncated++;
          if (!parsed.routes().isEmpty()) online.put(id, parsed.routes());
          returned += parsed.routes().size();
          if (parsed.partial()) {
            partial.add(id);
            continue;
          }
        }
        if (Long.valueOf(-1L).equals(row.get(2))) {
          errors.add(id);
          continue;
        }
        List<?> ids = (List<?>) row.get(2);
        if (!ids.isEmpty()) {
          List<String> registered = new ArrayList<>(ids.size());
          for (Object device : ids) registered.add((String) device);
          devices.put(id, registered);
          count += ids.size();
        }
      }
      long end = System.nanoTime();
      metrics.parse(PATH, end - parseStart);
      metrics.routeLookup(
          PATH,
          members.size(),
          returned,
          expired,
          corrupt,
          truncated,
          partial.size(),
          failed.size(),
          end - start);
      metrics.jointDevices(members.size() - failed.size() - partial.size(), count, errors.size());
      return new Snapshot(online, devices, failed, partial, errors);
    } catch (RuntimeException ex) {
      long now = System.currentTimeMillis();
      if (retryAfter.getAndSet(now + 5000L) <= now) {
        log.warn("Joint read unavailable, using V2 pipelines for 5s: {}", ex.toString());
      }
      metrics.routeLookupFailure(PATH, members.size(), System.nanoTime() - start);
      return null;
    }
  }
}
