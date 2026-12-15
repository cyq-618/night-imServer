package com.nightim.common.presence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class PresenceCodecV2Test {

  @Test
  void encodesAndDecodesAllFields() {
    PresenceValueV2 value = new PresenceValueV2("connect-01", "conn-A", 1_900_000_120_000L);

    String raw = PresenceCodecV2.encode(value);

    assertThat(raw)
        .contains("\"node_id\":\"connect-01\"")
        .contains("\"connection_id\":\"conn-A\"")
        .contains("\"expire_at\":1900000120000");
    assertThat(PresenceCodecV2.decode(raw)).contains(value);
  }

  @Test
  void decodesRegardlessOfPropertyOrder() {
    String raw = "{\"expire_at\":1900000120000,\"connection_id\":\"c\",\"node_id\":\"n\"}";

    assertThat(PresenceCodecV2.decode(raw))
        .contains(new PresenceValueV2("n", "c", 1_900_000_120_000L));
  }

  @Test
  void decodesDeviceIdWithColonVerbatim() {
    PresenceValueV2 value = new PresenceValueV2("n", "c", 1L);

    String raw = PresenceCodecV2.encode(value);

    assertThat(PresenceCodecV2.decode(raw)).contains(value);
  }

  @Test
  void rejectsCorruptOrIncompleteValues() {
    assertThat(PresenceCodecV2.decode(null)).isEmpty();
    assertThat(PresenceCodecV2.decode("")).isEmpty();
    assertThat(PresenceCodecV2.decode("not-json")).isEmpty();
    assertThat(PresenceCodecV2.decode("[]")).isEmpty();
    assertThat(PresenceCodecV2.decode("{\"node_id\":\"n\"}")).isEmpty();
    assertThat(PresenceCodecV2.decode("{\"node_id\":\"\",\"connection_id\":\"c\",\"expire_at\":1}"))
        .isEmpty();
    assertThat(
            PresenceCodecV2.decode(
                "{\"node_id\":\"n\",\"connection_id\":\"c\",\"expire_at\":\"1\"}"))
        .isEmpty();
    assertThat(
            PresenceCodecV2.decode("{\"node_id\":\"n\",\"connection_id\":\"c\",\"expire_at\":1.5}"))
        .isEmpty();
    assertThat(PresenceCodecV2.decode("{\"node_id\":1,\"connection_id\":\"c\",\"expire_at\":1}"))
        .isEmpty();
  }

  @Test
  void rejectsInvalidValuesOnEncode() {
    assertThatThrownBy(() -> PresenceCodecV2.encode(null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> PresenceCodecV2.encode(new PresenceValueV2(" ", "c", 1L)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> PresenceCodecV2.encode(new PresenceValueV2("n", "", 1L)))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
