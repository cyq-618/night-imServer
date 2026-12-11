package com.nightim.common.grpc;

import io.grpc.Server;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** gRPC 服务生命周期包装：停止时先拒绝新调用，等待在途调用完成，超时后再强制关闭。 直接使用 Server#shutdown 不会等待，进程退出时可能截断正在处理的消息。 */
public class GracefulGrpcServer implements AutoCloseable {

  private static final Logger log = LoggerFactory.getLogger(GracefulGrpcServer.class);

  private final Server server;
  private final long awaitSeconds;

  /** 创建优雅停机包装。 */
  public GracefulGrpcServer(Server server, long awaitSeconds) {
    this.server = server;
    this.awaitSeconds = awaitSeconds;
  }

  /** 启动 gRPC 服务并开始接收调用。 */
  public void start() throws IOException {
    server.start();
  }

  /** 获取 gRPC 服务监听端口。 */
  public int port() {
    return server.getPort();
  }

  /** 先拒绝新调用，等待在途调用至多 awaitSeconds 秒，超时强制关闭。 */
  @Override
  public void close() {
    int port = server.getPort();
    server.shutdown();
    try {
      if (!server.awaitTermination(awaitSeconds, TimeUnit.SECONDS)) {
        server.shutdownNow();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      server.shutdownNow();
    }
    log.info("gRPC server stopped: port={}", port);
  }
}
