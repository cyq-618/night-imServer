package com.nightim.dispatch.presence;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.common.presence.PresenceCodecV2;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.common.presence.PresenceValueV2;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PresenceHashParserTest {

  private static final long NOW = 1_900_000_000_000L;

  @Test
  void filtersExpiredAndCorruptFields() {
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("dev-live", value("node-a", "conn-a", NOW + 10));
    fields.put("dev-equal", value("node-b", "conn-b", NOW));
    fields.put("dev-expired", value("node-c", "conn-c", NOW - 1));
    fields.put("dev-corrupt", "{not-json");
    fields.put("dev-empty", "");

    PresenceHashParser.ParsedMember parsed = PresenceHashParser.parse(7L, 8L, fields, NOW, 10);

    assertThat(parsed.routes()).extracting(PresenceRoute::deviceId).containsExactly("dev-live");
    assertThat(parsed.expired()).isEqualTo(2);
    assertThat(parsed.corrupt()).isEqualTo(2);
    assertThat(parsed.truncated()).isFalse();
    assertThat(parsed.partial()).isTrue();
    assertThat(parsed.memberId()).isEqualTo(8L);
  }

  @Test
  void sortsByExpireDescThenDeviceIdAscAndTruncates() {
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("dev-c", value("node-c", "conn-c", NOW + 300));
    fields.put("dev-b", value("node-b", "conn-b", NOW + 200));
    fields.put("dev-a", value("node-a", "conn-a", NOW + 300));

    PresenceHashParser.ParsedMember parsed = PresenceHashParser.parse(1L, 2L, fields, NOW, 2);

    assertThat(parsed.routes())
        .extracting(PresenceRoute::deviceId)
        .containsExactly("dev-a", "dev-c");
    assertThat(parsed.truncated()).isTrue();
    assertThat(parsed.partial()).isTrue();
    assertThat(parsed.routes().get(0).tenantId()).isEqualTo(1L);
    assertThat(parsed.routes().get(0).memberId()).isEqualTo(2L);
    assertThat(parsed.routes().get(0).nodeId()).isEqualTo("node-a");
    assertThat(parsed.routes().get(0).connectionId()).isEqualTo("conn-a");
  }

  @Test
  void treatsEmptyFieldsAsDefinitelyOffline() {
    PresenceHashParser.ParsedMember parsed = PresenceHashParser.parse(1L, 2L, Map.of(), NOW, 10);

    assertThat(parsed.routes()).isEmpty();
    assertThat(parsed.expired()).isZero();
    assertThat(parsed.corrupt()).isZero();
    assertThat(parsed.partial()).isFalse();
  }

  private static String value(String node, String connection, long expireAt) {
    return PresenceCodecV2.encode(new PresenceValueV2(node, connection, expireAt));
  }
}
