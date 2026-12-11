package com.nightim.message.grpc;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "nightim.message.grpc")
public record MessageGrpcProperties(
    /** gRPC 监听端口。 */
    int port) {}
