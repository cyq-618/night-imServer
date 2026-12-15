package com.nightim.gateway.read;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.common.error.ErrorCode;
import com.nightim.common.nacos.NacosServices;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.gateway.read.dto.ConversationReadCursorView;
import com.nightim.gateway.read.dto.ConversationUnreadView;
import com.nightim.gateway.sync.MessageClientProperties;
import com.nightim.gateway.web.InternalRestClients;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** 调用 Message 的会话未读内部接口。未读查询失败只降级为空列表， 不影响会话列表主流程；"标记已读"属于用户动作，失败原样抛出。 */
@Component
public class MessageUnreadClient {

  private static final Logger log = LoggerFactory.getLogger(MessageUnreadClient.class);
  private static final String ACTOR_MEMBER_ID_HEADER = "X-Actor-Member-Id";

  private final RestClient restClient;
  private final ObjectMapper objectMapper;

  /** 创建未读内部客户端。 */
  public MessageUnreadClient(
      MessageClientProperties properties,
      ObjectMapper objectMapper,
      ServiceInstanceSelector selector) {
    this.restClient =
        InternalRestClients.create(properties.baseUrl(), selector, NacosServices.MESSAGE);
    this.objectMapper = objectMapper;
  }

  /** 查询当前成员所有活跃会话的未读数；Message 不可用时返回空列表，红点降级为无未读。 */
  public List<ConversationUnreadView> listUnread(long tenantId, long memberId) {
    try {
      ApiResponse<List<ConversationUnreadView>> response =
          restClient
              .get()
              .uri("/internal/v1/tenants/{tenantId}/unread", tenantId)
              .header(ACTOR_MEMBER_ID_HEADER, String.valueOf(memberId))
              .retrieve()
              .body(new ParameterizedTypeReference<>() {});
      if (response == null || !response.success() || response.data() == null) {
        return List.of();
      }
      return response.data();
    } catch (RestClientResponseException e) {
      if (e.getStatusCode().is5xxServerError()) {
        // 只有 Message 服务端故障才降级为空列表；4xx 是业务错误，不能静默吞掉。
        log.warn(
            "Conversation unread unavailable: tenantId={}, memberId={}, error={}",
            tenantId,
            memberId,
            e.toString());
        return List.of();
      }
      throw toBusinessException(e);
    } catch (RestClientException e) {
      log.warn(
          "Conversation unread unavailable: tenantId={}, memberId={}, error={}",
          tenantId,
          memberId,
          e.toString());
      return List.of();
    }
  }

  /** 把整个会话标记为已读，返回推进后的水位；业务错误码原样透传。 */
  public ConversationReadCursorView markRead(long tenantId, long memberId, long conversationId) {
    try {
      ApiResponse<ConversationReadCursorView> response =
          restClient
              .post()
              .uri(
                  "/internal/v1/tenants/{tenantId}/conversations/{conversationId}/read",
                  tenantId,
                  conversationId)
              .header(ACTOR_MEMBER_ID_HEADER, String.valueOf(memberId))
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
