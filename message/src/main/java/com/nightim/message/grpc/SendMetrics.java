package com.nightim.message.grpc;

import com.nightim.message.message.dto.SendAckStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 发送链路服务端指标。发送走 Connect -> Message 的 gRPC，不经 HTTP，Micrometer 的 HTTP 计时不覆盖发送路径； 这里按结果分类计数（发送量，QPS 由
 * rate 派生）并统计服务端处理耗时（入库延迟）。
 */
@Component
public class SendMetrics {

  private final Map<SendAckStatus, Counter> totals = new EnumMap<>(SendAckStatus.class);
  private final Counter internalError;
  private final Timer duration;

  /** 注册发送计数与耗时指标。 */
  public SendMetrics(MeterRegistry meterRegistry) {
    for (SendAckStatus status : SendAckStatus.values()) {
      totals.put(
          status,
          Counter.builder("nightim.message.send.total")
              .tag("status", status.name().toLowerCase())
              .register(meterRegistry));
    }
    this.internalError =
        Counter.builder("nightim.message.send.total")
            .tag("status", "internal_error")
            .register(meterRegistry);
    this.duration =
        Timer.builder("nightim.message.send.duration")
            .description("发送请求服务端处理耗时（gRPC SendMessage 从接收到返回）")
            .publishPercentileHistogram()
            .minimumExpectedValue(java.time.Duration.ofMillis(1))
            .maximumExpectedValue(java.time.Duration.ofSeconds(30))
            .register(meterRegistry);
  }

  /** 记录一次发送结果：按状态计数并累计处理耗时。 */
  public void record(SendAckStatus status, Duration elapsed) {
    totals.get(status).increment();
    duration.record(elapsed);
  }

  /** 记录一次未映射到业务状态的内部异常。 */
  public void internalError(Duration elapsed) {
    internalError.increment();
    duration.record(elapsed);
  }
}
