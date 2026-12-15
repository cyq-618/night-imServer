package com.nightim.common.metrics;

/**
 * 性能排障抽样器：按稳定哈希对消息/分片标识做确定性抽样。
 *
 * <p>用于日志层面的单消息、单分片时间追踪，不作为 Prometheus 标签；samplePermille=0 关闭（默认），1000 表示全量。 同一 key
 * 每次结果一致，便于重复采样与对照；不消费随机数，避免监控自身竞争。
 */
public final class PerfTrace {

  private static final PerfTrace DISABLED = new PerfTrace(0);
  private static final long MIX = 0x9E3779B97F4A7C15L;

  private final int samplePermille;

  /** 创建抽样器；千分比超出范围时归一化到 0..1000。 */
  public PerfTrace(int samplePermille) {
    this.samplePermille = Math.max(0, Math.min(1000, samplePermille));
  }

  /** 返回关闭抽样的实例。 */
  public static PerfTrace disabled() {
    return DISABLED;
  }

  /** 返回抽样千分比。 */
  public int samplePermille() {
    return samplePermille;
  }

  /** 判断 key 是否命中抽样；空 key 不采样，避免日志无法关联。 */
  public boolean sampled(String key) {
    if (samplePermille <= 0 || key == null || key.isEmpty()) {
      return false;
    }
    if (samplePermille >= 1000) {
      return true;
    }
    long hash = mix(key.hashCode() ^ MIX);
    return Math.floorMod(hash, 1000L) < samplePermille;
  }

  /** 64 位混合打散低位相关性。 */
  private static long mix(long value) {
    long z = value + MIX;
    z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
    z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
    return z ^ (z >>> 31);
  }
}
