package com.nightim.message.search.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.message.search.store.DisabledMessageSearchStore;
import com.nightim.message.search.store.ElasticsearchMessageSearchStore;
import com.nightim.message.search.store.MessageSearchStore;
import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(MessageSearchProperties.class)
public class MessageSearchConfiguration {

  /** 创建低层 ES RestClient，仅搜索启用时装配。 */
  @Bean(destroyMethod = "close")
  @ConditionalOnProperty(prefix = "nightim.message.search", name = "enabled", havingValue = "true")
  public RestClient messageSearchRestClient(MessageSearchProperties properties) {
    HttpHost[] hosts = properties.uris().stream().map(HttpHost::create).toArray(HttpHost[]::new);
    return RestClient.builder(hosts)
        .setRequestConfigCallback(
            config ->
                config
                    .setConnectTimeout(properties.connectTimeoutMs())
                    .setSocketTimeout(properties.socketTimeoutMs()))
        .build();
  }

  /** 搜索启用时装配 ES 搜索存储。 */
  @Bean
  @ConditionalOnProperty(prefix = "nightim.message.search", name = "enabled", havingValue = "true")
  public MessageSearchStore elasticsearchMessageSearchStore(
      RestClient messageSearchRestClient,
      MessageSearchProperties properties,
      ObjectMapper objectMapper) {
    return new ElasticsearchMessageSearchStore(messageSearchRestClient, properties, objectMapper);
  }

  /** 搜索关闭时装配返回 50301 的空存储。 */
  @Bean
  @ConditionalOnProperty(
      prefix = "nightim.message.search",
      name = "enabled",
      havingValue = "false",
      matchIfMissing = true)
  public MessageSearchStore disabledMessageSearchStore() {
    return new DisabledMessageSearchStore();
  }
}
