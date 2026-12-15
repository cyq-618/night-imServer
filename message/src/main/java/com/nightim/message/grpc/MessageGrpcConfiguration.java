package com.nightim.message.grpc;

import com.nightim.common.executor.ExecutorRegistry;
import com.nightim.common.grpc.GracefulGrpcServer;
import com.nightim.message.message.service.MessageSendService;
import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(MessageGrpcProperties.class)
public class MessageGrpcConfiguration {

  private static final Logger log = LoggerFactory.getLogger(MessageGrpcConfiguration.class);

  /** 装配带优雅停机的 gRPC 服务端。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public GracefulGrpcServer messageGrpcServer(
      MessageGrpcProperties properties,
      MessageSendService sendService,
      SendMetrics sendMetrics,
      ExecutorRegistry executorRegistry) {
    Server server =
        NettyServerBuilder.forPort(properties.port())
            .executor(executorRegistry.get("message-grpc"))
            .addService(new MessageGrpcService(sendService, sendMetrics))
            .build();
    log.info("Message gRPC server configured: port={}", properties.port());
    return new GracefulGrpcServer(server, 5);
  }
}
