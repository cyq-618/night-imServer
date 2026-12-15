package com.nightim.dispatch.presence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BatchResultTest {

  @Test
  void keepsDefensiveCopies() {
    Map<Long, List<String>> values = new LinkedHashMap<>();
    values.put(1L, List.of("a"));
    Set<Long> failed = new LinkedHashSet<>();
    failed.add(2L);
    BatchResult<String> result = new BatchResult<>(values, failed, Set.of(1L));

    values.clear();
    failed.clear();

    assertThat(result.values()).containsOnlyKeys(1L);
    assertThat(result.failedMemberIds()).containsExactly(2L);
    assertThat(result.partialMemberIds()).containsExactly(1L);
  }

  @Test
  void rejectsMemberBothSucceededAndFailed() {
    assertThatThrownBy(() -> new BatchResult<String>(Map.of(1L, List.of()), Set.of(1L), Set.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void rejectsPartialMemberMissingFromValues() {
    assertThatThrownBy(() -> new BatchResult<String>(Map.of(1L, List.of()), Set.of(), Set.of(2L)))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
