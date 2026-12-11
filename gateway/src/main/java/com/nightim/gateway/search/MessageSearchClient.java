package com.nightim.gateway.search;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.common.error.ErrorCode;
import com.nightim.common.nacos.NacosServices;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.gateway.search.dto.MessageSearchRequest;
import com.nightim.gateway.search.dto.MessageSearchResponse;
import com.nightim.gateway.sync.MessageClientProperties;
import com.nightim.gateway.web.InternalRestClients;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** 调用 Message 内部搜索接口。actor 身份来自 access token， 会话成员资格与 ES 查询全部由 Message 校验，Gateway 只做透传。 */
@Component
public class MessageSearchClient {

  private static final String ACTOR_MEMBER_ID_HEADER = "X-Actor-Member-Id";

  private final RestClient restClient;
  private final ObjectMapper objectMapper;

  /** 创建搜索内部客户端。 */
  public MessageSearchClient(
      MessageClientProperties properties,
      ObjectMapper objectMapper,
      ServiceInstanceSelector selector) {
    this.restClient =
        InternalRestClients.create(properties.baseUrl(), selector, NacosServices.MESSAGE);
    this.objectMapper = objectMapper;
  }

  /** 转发搜索条件到 Message；ES 未启用等下游错误按原始错误码透出。 */
  public MessageSearchResponse search(long tenantId, long memberId, MessageSearchRequest request) {
    try {
      ApiResponse<MessageSearchResponse> response =
          restClient
              .post()
              .uri("/internal/v1/tenants/{tenantId}/search/messages", tenantId)
              .header(ACTOR_MEMBER_ID_HEADER, String.valueOf(memberId))
              .body(request)
              .retrieve()
              .body(new ParameterizedTypeReference<>() {});
      if (response == null || !response.success() || response.data() == null) {
        throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE);
      }
      return response.data();
    } catch (RestClientResponseException e) {
      throw toBusinessException(e);
    } catch (RestClientException e) {
      throw new BusinessException(
          CommonErrorCode.SERVICE_UNAVAILABLE, CommonErrorCode.SERVICE_UNAVAILABLE.message(), e);
    }
  }

  /** 解析 Message 统一错误体并原样抛出；非标准响应降级为 50301。 */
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
