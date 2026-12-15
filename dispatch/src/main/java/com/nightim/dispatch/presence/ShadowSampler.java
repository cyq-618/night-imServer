package com.nightim.dispatch.presence;

/** SHADOW 模式的稳定抽样器：按完整租户 + 成员对做确定性哈希，保证同一成员每次采样结果一致。 */
public final class ShadowSampler {

  private static final long MIX_TENANT = 0x9E3779B97F4A7C15L;
  private static final long MIX_MEMBER = 0xC2B2AE3D27D4EB4FL;

  /** 工具类禁止实例化。 */
  private ShadowSampler() {}

  /** 按千分比判断该租户成员对是否进入对照采样；permille <= 0 恒不采样，>= 1000 恒采样。 */
  public static boolean sampled(long tenantId, long memberId, int permille) {
    if (permille <= 0) {
      return false;
    }
    if (permille >= 1000) {
      return true;
    }
    long hash = mix(tenantId * MIX_TENANT ^ memberId * MIX_MEMBER);
    return Math.floorMod(hash, 1000L) < permille;
  }

  /** 64 位混合函数，打散低位相关性。 */
  private static long mix(long value) {
    long z = value + 0x9E3779B97F4A7C15L;
    z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
    z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
    return z ^ (z >>> 31);
  }
}
