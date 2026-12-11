package com.nightim.message.search.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ES 搜索配置。enabled=false 时搜索接口返回 50301，消息发送、撤回与同步完全不受影响。 analyzer 默认 standard；服务器安装 IK 后可改为
 * ik_max_word，索引名需同步升级版本。
 */
@ConfigurationProperties(prefix = "nightim.message.search")
public record MessageSearchProperties(
    /** 是否启用搜索。 */
    boolean enabled,
    /** ES 节点地址列表。 */
    List<String> uris,
    /** 索引名。 */
    String index,
    /** 分词器名。 */
    String analyzer,
    /** 默认分页大小。 */
    int defaultPageSize,
    /** 最大分页大小。 */
    int maxPageSize,
    /** 重建每批大小。 */
    int reindexBatchSize,
    /** 连接超时毫秒数。 */
    int connectTimeoutMs,
    /** 读超时毫秒数。 */
    int socketTimeoutMs) {

  /** 创建搜索配置，缺失项填充默认值。 */
  public MessageSearchProperties {
    if (uris == null || uris.isEmpty()) {
      uris = List.of("http://127.0.0.1:9200");
    }
    if (index == null || index.isBlank()) {
      index = "nightim_message_v1";
    }
    if (analyzer == null || analyzer.isBlank()) {
      analyzer = "standard";
    }
    if (defaultPageSize <= 0) {
      defaultPageSize = 20;
    }
    if (maxPageSize <= 0) {
      maxPageSize = 50;
    }
    if (reindexBatchSize <= 0) {
      reindexBatchSize = 200;
    }
    if (connectTimeoutMs <= 0) {
      connectTimeoutMs = 2000;
    }
    if (socketTimeoutMs <= 0) {
      socketTimeoutMs = 5000;
    }
  }
}
