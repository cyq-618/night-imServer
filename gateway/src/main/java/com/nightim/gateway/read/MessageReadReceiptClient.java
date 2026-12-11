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
import com.nightim.gateway.read.dto.ReadReceiptReportRequest;
import com.nightim.gateway.read.dto.ReadReceiptReportResult;
import com.nightim.gateway.read.dto.ReadReceiptView;
import com.nightim.gateway.sync.MessageClientProperties;
import com.nightim.gateway.web.InternalRestClients;
import java.util.List;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** 调用 Message 的已读名单内部接口。actor 身份来自 access token， 通过内部请求头传给 Message；Gateway 不直接读写已读表。 */
@Component
public class MessageReadReceiptClient {

  private static final String ACTOR_MEMBER_ID_HEADER = "X-Actor-Member-Id";

  private final RestClient restClient;
  private final ObjectMapper objectMapper;

  /** 创建已读回执内部客户端。 */
  public MessageReadReceiptClient(
      MessageClientProperties properties,
      ObjectMapper objectMapper,
      ServiceInstanceSelector selector) {
    this.restClient =
        InternalRestClients.create(properties.baseUrl(), selector, NacosServices.MESSAGE);
    this.objectMapper = objectMapper;
  }

  /** 查询消息已读汇总，跨会话或消息不存在由 Message 判定。 */
  public ReadReceiptView listReadReceipts(long tenantId, long memberId, String messageId) {
    try {
      ApiResponse<ReadReceiptView> response =
          restClient
              .get()
              .uri(
                  "/internal/v1/tenants/{tenantId}/messages/{messageId}/read-receipts",
                  tenantId,
                  messageId)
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

  /** 上报已读列表，空请求体按空列表处理，幂等落库由 Message 保证。 */
  public ReadReceiptReportResult reportReadReceipts(
      long tenantId, long memberId, long conversationId, ReadReceiptReportRequest request) {
    List<ReadReceiptReportRequest.Item> items =
        request == null || request.items() == null ? List.of() : request.items();
    try {
      ApiResponse<ReadReceiptReportResult> response =
          restClient
              .post()
              .uri(
                  "/internal/v1/tenants/{tenantId}/conversations/{conversationId}/read-receipts",
                  tenantId,
                  conversationId)
              .header(ACTOR_MEMBER_ID_HEADER, String.valueOf(memberId))
              .body(new ReadReceiptReportRequest(items))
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
