package com.nightim.gateway.auth;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.common.error.ErrorCode;
import com.nightim.common.nacos.NacosServices;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.gateway.web.InternalRestClients;
import java.util.List;
import java.util.Map;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** 调用 Core 内部身份接口。Core 不可用时统一返回 50301，不把底层异常细节透给客户端。 */
@Component
public class CoreIdentityClient {

  /** 用户租户成员关系。 */
  public record MembershipDto(
      /** 租户 ID。 */
      long tenantId,
      /** 租户编码。 */
      String tenantCode,
      /** 租户名称。 */
      String tenantName,
      /** 成员 ID。 */
      long memberId,
      /** 显示名。 */
      String displayName,
      /** 成员状态。 */
      String status,
      /** 角色列表。 */
      List<String> roles) {}

  /** 成员状态变更结果。 */
  public record MemberStatusDto(
      /** 成员 ID。 */
      long memberId,
      /** 用户 ID。 */
      long userId,
      /** 变更前状态。 */
      String previousStatus,
      /** 变更后状态。 */
      String status) {}

  private final RestClient restClient;
  private final ObjectMapper objectMapper;

  /** 创建调用 Core 身份接口的客户端。 */
  public CoreIdentityClient(
      AuthProperties properties, ObjectMapper objectMapper, ServiceInstanceSelector selector) {
    this.restClient =
        InternalRestClients.create(properties.coreBaseUrl(), selector, NacosServices.MESSAGE);
    this.objectMapper = objectMapper;
  }

  /** 查询用户在各租户的成员关系；Core 不可达统一降级为 50301。 */
  public List<MembershipDto> listMemberships(long userId) {
    try {
      ApiResponse<List<MembershipDto>> response =
          restClient
              .get()
              .uri("/internal/v1/users/{userId}/memberships", userId)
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

  /** 修改成员状态；Core 返回业务错误码时原样透出。 */
  public MemberStatusDto changeMemberStatus(long tenantId, long memberId, String status) {
    try {
      ApiResponse<MemberStatusDto> response =
          restClient
              .patch()
              .uri("/internal/v1/tenants/{tenantId}/members/{memberId}/status", tenantId, memberId)
              .body(Map.of("status", status))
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

  /** Core 已把业务错误码放在统一响应体里，这里解析后原样抛出；解析失败才降级为 50301。 */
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
