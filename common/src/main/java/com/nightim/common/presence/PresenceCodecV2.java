package com.nightim.common.presence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Optional;

/**
 * V2 成员级 Presence Hash 值的 JSON 编解码。
 *
 * <p>JSON 固定包含 node_id、connection_id、expire_at 三个字段；解码按字段名读取，不依赖属性顺序。 字段缺失、类型不符或 JSON
 * 损坏统一返回空，由调用方区分「字段缺失」与「值损坏」并计数。
 */
public final class PresenceCodecV2 {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String FIELD_NODE_ID = "node_id";
  private static final String FIELD_CONNECTION_ID = "connection_id";
  private static final String FIELD_EXPIRE_AT = "expire_at";

  /** 工具类禁止实例化。 */
  private PresenceCodecV2() {}

  /** 序列化为 UTF-8 JSON 字符串；nodeId / connectionId 为空时抛 IllegalArgumentException。 */
  public static String encode(PresenceValueV2 value) {
    if (value == null || isBlank(value.nodeId()) || isBlank(value.connectionId())) {
      throw new IllegalArgumentException(
          "Presence V2 value requires non-blank nodeId and connectionId");
    }
    ObjectNode node = MAPPER.createObjectNode();
    node.put(FIELD_NODE_ID, value.nodeId());
    node.put(FIELD_CONNECTION_ID, value.connectionId());
    node.put(FIELD_EXPIRE_AT, value.expireAt());
    try {
      return MAPPER.writeValueAsString(node);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Presence V2 encode failed", e);
    }
  }

  /** 解码 V2 Hash 值；JSON 损坏、非对象或任一字段缺失/类型不符时返回空。 */
  public static Optional<PresenceValueV2> decode(String raw) {
    if (isBlank(raw)) {
      return Optional.empty();
    }
    try {
      JsonNode node = MAPPER.readTree(raw);
      if (node == null || !node.isObject()) {
        return Optional.empty();
      }
      JsonNode nodeId = node.get(FIELD_NODE_ID);
      JsonNode connectionId = node.get(FIELD_CONNECTION_ID);
      JsonNode expireAt = node.get(FIELD_EXPIRE_AT);
      if (nodeId == null || !nodeId.isTextual() || isBlank(nodeId.asText())) {
        return Optional.empty();
      }
      if (connectionId == null || !connectionId.isTextual() || isBlank(connectionId.asText())) {
        return Optional.empty();
      }
      if (expireAt == null || !expireAt.isIntegralNumber() || !expireAt.canConvertToLong()) {
        return Optional.empty();
      }
      return Optional.of(
          new PresenceValueV2(nodeId.asText(), connectionId.asText(), expireAt.asLong()));
    } catch (JsonProcessingException e) {
      return Optional.empty();
    }
  }

  /** 判断字符串是否为空白。 */
  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }
}
