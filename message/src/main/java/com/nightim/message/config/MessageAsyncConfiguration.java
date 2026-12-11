package com.nightim.message.config;

import com.nightim.common.executor.ExecutorDefinition;
import com.nightim.common.executor.ExecutorRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.concurrent.Executor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 事务提交后的副本展开、MQ 发布、搜索索引与 gRPC 服务线程池统一在这里创建。 所有池都有界且带指标；队列满时丢弃可降级任务，由同步水位或重建接口兜底。 */
@Configuration
public class MessageAsyncConfiguration {

  /** 创建 Message 线程池目录：事件发布、搜索索引与 gRPC 服务各自隔离。 */
  @Bean
  public ExecutorRegistry messageExecutorRegistry(
      MeterRegistry meterRegistry,
      @Value("${nightim.message.executor.event.threads:4}") int eventThreads,
      @Value("${nightim.message.executor.event.queue-capacity:300}") int eventQueueCapacity,
      @Value("${nightim.message.executor.search.queue-capacity:1000}") int searchQueueCapacity,
      @Value("${nightim.message.executor.grpc.core-size:16}") int grpcCoreSize,
      @Value("${nightim.message.executor.grpc.max-size:32}") int grpcMaxSize,
      @Value("${nightim.message.executor.grpc.queue-capacity:128}") int grpcQueueCapacity) {

    return new ExecutorRegistry(
        List.of(
            new ExecutorDefinition(
                "message-event",
                eventThreads,
                eventThreads,
                eventQueueCapacity,
                ExecutorDefinition.RejectionPolicy.ABORT,
                2),
            new ExecutorDefinition(
                "message-search",
                1,
                1,
                searchQueueCapacity,
                ExecutorDefinition.RejectionPolicy.ABORT,
                2),
            new ExecutorDefinition(
                "message-grpc",
                grpcCoreSize,
                grpcMaxSize,
                grpcQueueCapacity,
                ExecutorDefinition.RejectionPolicy.ABORT,
                5)),
        meterRegistry);
  }

  /** 暴露事件发布执行器视图，提交任务时自动传播 MDC。 */
  @Bean(name = "messageEventExecutor")
  public Executor messageEventExecutor(ExecutorRegistry executorRegistry) {
    return executorRegistry.executor("message-event");
  }

  /** 暴露搜索索引执行器视图，单线程保证同消息索引与撤回更新有序。 */
  @Bean(name = "messageSearchExecutor")
  public Executor messageSearchExecutor(ExecutorRegistry executorRegistry) {
    return executorRegistry.executor("message-search");
  }
}
