package com.nightim.dispatch.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.dispatch.device.DeviceRegistryReader;
import com.nightim.dispatch.metrics.DispatchPerfMetrics;
import com.nightim.dispatch.metrics.PresenceReadMetrics;
import com.nightim.dispatch.offline.OfflineMessageStore;
import com.nightim.dispatch.offline.OfflineMessageWriter;
import com.nightim.dispatch.presence.PresenceRouteLocator;
import com.nightim.dispatch.push.PushClient;
import com.nightim.dispatch.push.PushDispatcher;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisClusterConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

/** D06：Redis Cluster 配置下必须自动关闭批写与联合读取，回到单键写与两批 Pipeline 读取。 */
class D06ClusterFallbackTest {

  @Test
  void clusterRedisDisablesBatchOfflineStoreAndJointReader() {
    StringRedisTemplate redis = mock(StringRedisTemplate.class);
    LettuceConnectionFactory clusterFactory =
        new LettuceConnectionFactory(
            new RedisClusterConfiguration(List.of("127.0.0.1:7000")),
            LettuceClientConfiguration.defaultConfiguration());
    assertThat(clusterFactory.isClusterAware()).isTrue();
    when(redis.getConnectionFactory()).thenReturn(clusterFactory);

    DispatchProperties properties =
        new DispatchProperties(
            new DispatchProperties.Mq(
                true, null, null, null, null, null, 4, 16, 0, 0, 30_000L, null, null, null, 2000),
            DispatchProperties.Presence.defaults(),
            new DispatchProperties.Push(100, 1000L),
            null,
            new DispatchProperties.Offline(true, 60_000L, 500, 20),
            Map.of());
    DispatchConfiguration configuration = new DispatchConfiguration();

    OfflineMessageStore store =
        configuration.offlineMessageStore(redis, new ObjectMapper(), properties, 32);
    assertThat(store.batched()).isFalse();

    PushDispatcher dispatcher =
        configuration.pushDispatcher(
            mock(PresenceRouteLocator.class),
            mock(PushClient.class),
            mock(DeviceRegistryReader.class),
            mock(OfflineMessageWriter.class),
            properties,
            PresenceReadMetrics.noop(),
            DispatchPerfMetrics.noop(),
            redis,
            true);
    assertThat(ReflectionTestUtils.getField(dispatcher, "jointReader")).isNull();
  }
}
