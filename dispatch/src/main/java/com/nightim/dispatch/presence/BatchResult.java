package com.nightim.dispatch.presence;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 批量查询结果：一个批次只能属于一个租户。
 *
 * <p>每个请求成员要么在 {@code values} 中（空列表且未标 partial 表示确定无记录），要么在 {@code failedMemberIds} 中，二者互斥且并集完整；
 * {@code partialMemberIds} 是 {@code values} 键的子集，表示部分字段损坏或超限的成员。
 */
public record BatchResult<T>(
    /** 成功返回的成员结果；空列表表示确定无记录。 */
    Map<Long, List<T>> values,
    /** 查询失败（超时、结果错位或整批异常）的成员 ID。 */
    Set<Long> failedMemberIds,
    /** 结果不完整（存在损坏字段或触发截断）的成员 ID，是 values 键的子集。 */
    Set<Long> partialMemberIds) {

  /** 创建不可变结果并校验互斥与子集约束。 */
  public BatchResult {
    values = values == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(values));
    failedMemberIds =
        failedMemberIds == null
            ? Set.of()
            : Collections.unmodifiableSet(new LinkedHashSet<>(failedMemberIds));
    partialMemberIds =
        partialMemberIds == null
            ? Set.of()
            : Collections.unmodifiableSet(new LinkedHashSet<>(partialMemberIds));
    for (Long memberId : failedMemberIds) {
      if (values.containsKey(memberId)) {
        throw new IllegalArgumentException(
            "Member cannot be both succeeded and failed: " + memberId);
      }
    }
    if (!values.keySet().containsAll(partialMemberIds)) {
      throw new IllegalArgumentException("Partial members must be present in values");
    }
  }
}
