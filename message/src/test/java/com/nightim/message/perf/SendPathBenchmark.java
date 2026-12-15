package com.nightim.message.perf;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.proto.ws.v1.Command;
import com.nightim.common.proto.ws.v1.MessageType;
import com.nightim.common.proto.ws.v1.SendMessageAck;
import com.nightim.common.proto.ws.v1.SendMessageRequest;
import com.nightim.common.proto.ws.v1.WsEnvelope;
import com.nightim.message.message.dto.MessagePayload;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 核心发送路径的纯 CPU 环节基准。只测本机可精确复现的部分（protobuf 编解码、JSON 序列化、UUID）， 不含 MySQL/RocketMQ 等无法在本机真实复现的 IO
 * 环节。用于定位"真正拖慢"的是哪一段。
 */
class SendPathBenchmark {

  private static final int WARMUP = 20_000;
  private static final int ITERATIONS = 200_000;

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  void runAll() {
    WsEnvelope sendFrame = sendMessageFrame();
    WsEnvelope ackFrame = sendAckFrame();
    MessagePayload textPayload = new MessagePayload("hello world", null, null, null, null, null);
    MessagePayload filePayload =
        new MessagePayload(null, "file-1", "photo.png", 1024L, "image/png", "sha256-abc");

    bench("ws_envelope_serialize(SEND_MESSAGE)", () -> sendFrame.toByteArray());
    bench("ws_envelope_parse(SEND_MESSAGE)", () -> parse(sendFrame.toByteArray()));
    bench("ws_envelope_serialize(SEND_ACK)", () -> ackFrame.toByteArray());
    bench("json_text_serialize(Jackson)", () -> write(textPayload));
    bench("json_text_serialize(hand-rolled)", () -> jsonText(textPayload));
    bench("json_file_serialize(Jackson)", () -> write(filePayload));
    bench("json_file_serialize(hand-rolled)", () -> jsonFile(filePayload));
    bench("json_roundtrip(Jackson write+read)", () -> read(write(textPayload)));
    bench("uuid_v4_generate", UUID::randomUUID);
  }

  /** 手写 text 消息 JSON（只序列化非空字段，字段名与 Jackson 默认一致）。 */
  private static String jsonText(MessagePayload p) {
    StringBuilder sb = new StringBuilder(32);
    sb.append("{\"text\":\"").append(escape(p.text())).append("\"}");
    return sb.toString();
  }

  /** 手写附件消息 JSON（fileSize 为 null 时省略，其他字段均非空）。 */
  private static String jsonFile(MessagePayload p) {
    StringBuilder sb = new StringBuilder(128);
    sb.append("{\"fileId\":\"")
        .append(escape(p.fileId()))
        .append("\",\"fileName\":\"")
        .append(escape(p.fileName()))
        .append("\",\"fileSize\":")
        .append(p.fileSize())
        .append(",\"contentType\":\"")
        .append(escape(p.contentType()))
        .append("\",\"checksum\":\"")
        .append(escape(p.checksum()))
        .append("\"}");
    return sb.toString();
  }

  /** 最小 JSON 字符串转义：反斜杠、双引号、控制字符。 */
  private static String escape(String s) {
    if (s == null) {
      return "";
    }
    StringBuilder out = new StringBuilder(s.length() + 8);
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '\\' -> out.append("\\\\");
        case '"' -> out.append("\\\"");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    return out.toString();
  }

  private static byte[] parse(byte[] bytes) {
    try {
      return WsEnvelope.parseFrom(bytes).toByteArray();
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  private static String write(MessagePayload payload) {
    try {
      return MAPPER.writeValueAsString(payload);
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  private static MessagePayload read(String json) {
    try {
      return MAPPER.readValue(json, MessagePayload.class);
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  private static WsEnvelope sendMessageFrame() {
    SendMessageRequest request =
        SendMessageRequest.newBuilder()
            .setConversationId("200")
            .setType(MessageType.TEXT)
            .setText("hello world")
            .build();
    return WsEnvelope.newBuilder()
        .setProtocolVersion(1)
        .setCommand(Command.SEND_MESSAGE)
        .setRequestId("req-1")
        .setClientMsgId("cmid-1")
        .setTimestamp(System.currentTimeMillis())
        .setSendMessage(request)
        .build();
  }

  private static WsEnvelope sendAckFrame() {
    SendMessageAck ack =
        SendMessageAck.newBuilder()
            .setStatus(com.nightim.common.proto.ws.v1.AckStatus.OK)
            .setMessageId("101")
            .setConversationId("200")
            .setSeq(7L)
            .setServerTimestamp(System.currentTimeMillis())
            .build();
    return WsEnvelope.newBuilder()
        .setProtocolVersion(1)
        .setCommand(Command.SEND_ACK)
        .setRequestId("req-1")
        .setClientMsgId("cmid-1")
        .setTimestamp(System.currentTimeMillis())
        .setSendAck(ack)
        .build();
  }

  private static void bench(String name, Runnable op) {
    for (int i = 0; i < WARMUP; i++) {
      op.run();
    }
    long start = System.nanoTime();
    for (int i = 0; i < ITERATIONS; i++) {
      op.run();
    }
    long totalNs = System.nanoTime() - start;
    double nsPerOp = (double) totalNs / ITERATIONS;
    System.out.printf("BENCH %-40s %9.0f ns/op  (%7.3f us/op)%n", name, nsPerOp, nsPerOp / 1000.0);
  }
}
