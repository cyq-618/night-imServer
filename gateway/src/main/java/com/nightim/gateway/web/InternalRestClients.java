package com.nightim.gateway.web;

import com.nightim.common.nacos.ServiceInstance;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.common.web.RequestIdFilter;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.MDC;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Gateway -> Core/Message 的内部 HTTP 客户端模板。 统一连接/读超时，并把当前请求的 X-Request-Id 透传下去，方便两个服务日志与 Gateway 串联。
 * 配置了服务发现时按实例轮询改写目标地址；发现为空或失败时保留配置里的 base-url。
 */
public final class InternalRestClients {

  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
  private static final Duration READ_TIMEOUT = Duration.ofSeconds(3);

  /** 私有构造器，禁止实例化。 */
  private InternalRestClients() {}

  /** 构建不带服务发现的 RestClient。 */
  public static RestClient create(String baseUrl) {
    return create(baseUrl, null, null);
  }

  /** 构建带固定超时、请求 ID 透传与可选服务发现轮询的 RestClient；JDK 客户端以支持 PATCH。 */
  public static RestClient create(
      String baseUrl, ServiceInstanceSelector selector, String serviceName) {
    // JDK HttpClient 支持 PATCH；SimpleClientHttpRequestFactory 会报 Invalid HTTP method: PATCH。
    JdkClientHttpRequestFactory jdkFactory =
        new JdkClientHttpRequestFactory(
            HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
    jdkFactory.setReadTimeout(READ_TIMEOUT);
    ClientHttpRequestFactory requestFactory =
        selector == null
            ? jdkFactory
            : new LoadBalancedRequestFactory(jdkFactory, selector, serviceName);
    return RestClient.builder()
        .baseUrl(baseUrl)
        .requestFactory(requestFactory)
        .requestInterceptor(
            (request, body, execution) -> {
              String requestId = MDC.get(RequestIdFilter.MDC_KEY);
              if (requestId != null && !requestId.isBlank()) {
                request.getHeaders().set(RequestIdFilter.HEADER, requestId);
              }
              return execution.execute(request, body);
            })
        .build();
  }

  private static final class LoadBalancedRequestFactory implements ClientHttpRequestFactory {

    private final ClientHttpRequestFactory delegate;
    private final ServiceInstanceSelector selector;
    private final String serviceName;
    private final AtomicInteger next = new AtomicInteger();

    /** 创建负载均衡请求工厂。 */
    private LoadBalancedRequestFactory(
        ClientHttpRequestFactory delegate, ServiceInstanceSelector selector, String serviceName) {
      this.delegate = delegate;
      this.selector = selector;
      this.serviceName = serviceName;
    }

    /** 创建请求前先改写目标地址。 */
    @Override
    public ClientHttpRequest createRequest(URI uri, HttpMethod httpMethod) throws IOException {
      return delegate.createRequest(rewrite(uri), httpMethod);
    }

    /** 按实例轮询改写目标地址；发现为空或异常时保留原 URI，回退配置的 base-url。 */
    private URI rewrite(URI original) {
      List<ServiceInstance> instances;
      try {
        instances =
            selector.instances(serviceName).stream().filter(ServiceInstance::routable).toList();
      } catch (RuntimeException e) {
        return original;
      }
      if (instances.isEmpty()) {
        return original;
      }
      ServiceInstance picked =
          instances.get(Math.floorMod(next.getAndIncrement(), instances.size()));
      return UriComponentsBuilder.fromUri(original)
          .scheme("http")
          .host(picked.host())
          .port(picked.port())
          .build(true)
          .toUri();
    }
  }
}
