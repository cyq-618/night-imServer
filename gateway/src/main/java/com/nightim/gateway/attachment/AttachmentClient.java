package com.nightim.gateway.attachment;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.common.error.ErrorCode;
import com.nightim.common.nacos.NacosServices;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.gateway.attachment.dto.DownloadUrlView;
import com.nightim.gateway.attachment.dto.UploadCredentialRequest;
import com.nightim.gateway.attachment.dto.UploadCredentialView;
import com.nightim.gateway.sync.MessageClientProperties;
import com.nightim.gateway.web.InternalRestClients;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** 调用 Message 的附件内部接口。tenantId / memberId 来自 access token， Gateway 不直接访问对象存储，也不保存附件元数据。 */
@Component
public class AttachmentClient {

  private static final String ACTOR_MEMBER_ID_HEADER = "X-Actor-Member-Id";

  private final RestClient restClient;
  private final ObjectMapper objectMapper;

  /** 创建附件内部客户端。 */
  public AttachmentClient(
      MessageClientProperties properties,
      ObjectMapper objectMapper,
      ServiceInstanceSelector selector) {
    this.restClient =
        InternalRestClients.create(properties.baseUrl(), selector, NacosServices.MESSAGE);
    this.objectMapper = objectMapper;
  }

  /** 申请上传凭证，返回 fileId 与预签名 PUT URL；存储未配置时下游返回 50301。 */
  public UploadCredentialView createUploadCredential(
      long tenantId, long memberId, UploadCredentialRequest request) {
    try {
      ApiResponse<UploadCredentialView> response =
          restClient
              .post()
              .uri("/internal/v1/tenants/{tenantId}/attachments/upload-credentials", tenantId)
              .header(ACTOR_MEMBER_ID_HEADER, String.valueOf(memberId))
              .body(request)
              .retrieve()
              .body(new ParameterizedTypeReference<>() {});
      return requireData(response);
    } catch (RestClientResponseException e) {
      throw toBusinessException(e);
    } catch (RestClientException e) {
      throw unavailable(e);
    }
  }

  /** 获取附件下载预签名 URL；可见性判定由 Message 按文件状态与会话成员完成。 */
  public DownloadUrlView downloadUrl(long tenantId, long memberId, String fileId) {
    try {
      ApiResponse<DownloadUrlView> response =
          restClient
              .get()
              .uri(
                  "/internal/v1/tenants/{tenantId}/attachments/{fileId}/download-url",
                  tenantId,
                  fileId)
              .header(ACTOR_MEMBER_ID_HEADER, String.valueOf(memberId))
              .retrieve()
              .body(new ParameterizedTypeReference<>() {});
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
