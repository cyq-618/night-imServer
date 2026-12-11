package com.nightim.gateway.sync;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.common.error.ErrorCode;
import com.nightim.common.nacos.NacosServices;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.gateway.sync.dto.ConversationSyncView;
import com.nightim.gateway.sync.dto.ConversationWatermarkView;
import com.nightim.gateway.sync.dto.OfflineCacheView;
import com.nightim.gateway.sync.dto.RecallSyncView;
import com.nightim.gateway.web.InternalRestClients;
import java.net.URI;
import java.util.List;
import java.util.function.Function;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriBuilder;

/**
 * 调用 Message 的同步内部接口。tenantId / memberId / deviceId 全部来自 Gateway 解析的 access token，通过内部请求头传给
 * Message；Message 再做会话成员资格校验。
 */
@Component
public class MessageSyncClient {

  private static final String ACTOR_MEMBER_ID_HEADER = "X-Actor-Member-Id";
  private static final String DEVICE_ID_HEADER = "X-Device-Id";

  private final RestClient restClient;
  private final ObjectMapper objectMapper;

  /** 创建同步内部客户端。 */
  public MessageSyncClient(
      MessageClientProperties properties,
      ObjectMapper objectMapper,
      ServiceInstanceSelector selector) {
    this.restClient =
        InternalRestClients.create(properties.baseUrl(), selector, NacosServices.MESSAGE);
    this.objectMapper = objectMapper;
  }

  /** 拉取会话同步水位列表，供设备判断需要补齐的会话。 */
  public List<ConversationWatermarkView> listWatermarks(long tenantId, long memberId) {
    return get(
        memberId,
        null,
        builder ->
            builder.path("/internal/v1/tenants/{tenantId}/sync/conversations").build(tenantId),
        new ParameterizedTypeReference<>() {});
  }

  /** 按 afterSeq 增量拉取权威正文，limit 为空时由 Message 取默认分页。 */
  public ConversationSyncView syncConversation(
      long tenantId, long memberId, long conversationId, long afterSeq, Integer limit) {
    return get(
        memberId,
        null,
        builder -> {
          UriBuilder uri =
              builder
                  .path(
                      "/internal/v1/tenants/{tenantId}/sync/conversations/{conversationId}/messages")
                  .queryParam("afterSeq", afterSeq);
          if (limit != null) {
            uri.queryParam("limit", limit);
          }
          return uri.build(tenantId, conversationId);
        },
        new ParameterizedTypeReference<>() {});
  }

  /** 读取指定设备的离线缓存；deviceId 取自 token，作为独立请求头传给 Message。 */
  public OfflineCacheView readOffline(
      long tenantId,
      long memberId,
      String deviceId,
      long conversationId,
      long afterSeq,
      Integer limit) {
    return get(
        memberId,
        deviceId,
        builder -> {
          UriBuilder uri =
              builder
                  .path(
                      "/internal/v1/tenants/{tenantId}/sync/offline/conversations/{conversationId}")
                  .queryParam("afterSeq", afterSeq);
          if (limit != null) {
            uri.queryParam("limit", limit);
          }
          return uri.build(tenantId, conversationId);
        },
        new ParameterizedTypeReference<>() {});
  }

  /** 撤回补偿按 recalledAt 分页；游标由客户端持有，服务端不保存。 */
  public RecallSyncView listRecalls(
      long tenantId, long memberId, long conversationId, long afterRecalledAt, Integer limit) {
    return get(
        memberId,
        null,
        builder -> {
          UriBuilder uri =
              builder
                  .path(
                      "/internal/v1/tenants/{tenantId}/sync/conversations/{conversationId}/recalls")
                  .queryParam("afterRecalledAt", afterRecalledAt);
          if (limit != null) {
            uri.queryParam("limit", limit);
          }
          return uri.build(tenantId, conversationId);
        },
        new ParameterizedTypeReference<>() {});
  }

  /** 发起带身份的 GET 请求并解析统一响应。 */
  private <T> T get(
      long actorMemberId,
      String deviceId,
      Function<UriBuilder, URI> uriFunction,
      ParameterizedTypeReference<ApiResponse<T>> responseType) {
    try {
      RestClient.RequestHeadersSpec<?> request =
          restClient
              .get()
              .uri(uriFunction)
              .header(ACTOR_MEMBER_ID_HEADER, String.valueOf(actorMemberId));
      if (deviceId != null) {
        request = request.header(DEVICE_ID_HEADER, deviceId);
      }
      ApiResponse<T> response = request.retrieve().body(responseType);
      return requireData(response);
    } catch (RestClientResponseException e) {
      throw toBusinessException(e);
    } catch (RestClientException e) {
      throw unavailable(e);
    }
  }

  /** 校验响应成功并取出数据，否则报服务不可用。 */
  private static <T> T requireData(ApiResponse<T> response) {
    if (response == null || !response.success() || response.data() == null) {
      throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE);
    }
    return response.data();
  }

  /** 构造服务不可用异常。 */
  private static BusinessException unavailable(RestClientException e) {
    return new BusinessException(
        CommonErrorCode.SERVICE_UNAVAILABLE, CommonErrorCode.SERVICE_UNAVAILABLE.message(), e);
  }

  /** Message 的业务错误码放在统一响应体里，这里解析后原样抛出；解析失败才降级为 50301。 */
  private BusinessException toBusinessException(RestClientResponseException e) {
    try {
      ApiResponse<Object> response =
          objectMapper.readValue(
              e.getResponseBodyAsString(), new TypeReference<ApiResponse<Object>>() {});
      if (!response.success()) {
        ErrorCode errorCode = new RemoteErrorCode(response.code(), response.message());
        return new BusinessException(errorCode, response.message(), e);
      }
    } catch (JsonProcessingException ignored) {
      // 非标准错误体，按服务不可用处理。
    }
    return new BusinessException(
        CommonErrorCode.SERVICE_UNAVAILABLE, CommonErrorCode.SERVICE_UNAVAILABLE.message(), e);
  }

  /** 承载远端返回的错误码。 */
  private record RemoteErrorCode(
      /** 错误码。 */
      int code,
      /** 错误提示。 */
      String message)
      implements ErrorCode {}
}
