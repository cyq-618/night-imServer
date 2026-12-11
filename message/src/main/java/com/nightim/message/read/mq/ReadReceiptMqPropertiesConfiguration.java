package com.nightim.message.read.mq;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** 无条件注册已读 MQ 配置，保证消费者关闭时缓冲、监听器等 Bean 仍能注入配置。 */
@Configuration
@EnableConfigurationProperties(ReadReceiptMqProperties.class)
public class ReadReceiptMqPropertiesConfiguration {}
