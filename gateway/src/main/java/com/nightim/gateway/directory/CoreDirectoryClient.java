package com.nightim.gateway.directory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.common.error.ErrorCode;
import com.nightim.common.nacos.NacosServices;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.gateway.auth.AuthProperties;
import com.nightim.gateway.directory.dto.DepartmentNode;
import com.nightim.gateway.directory.dto.DirectoryMemberView;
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

/** 调用 Core 组织通讯录内部接口。Core 的业务错误码与 HTTP 状态原样透传，保证客户端看到同一套契约。 */
@Component
public class CoreDirectoryClient {

  private final RestClient restClient;
  private final ObjectMapper objectMapper;

  /** 创建通讯录内部客户端。 */
  public CoreDirectoryClient(
      AuthProperties properties, ObjectMapper objectMapper, ServiceInstanceSelector selector) {
    this.restClient =
        InternalRestClients.create(properties.coreBaseUrl(), selector, NacosServices.MESSAGE);
    this.objectMapper = objectMapper;
  }

  /** 查询租户部门树。 */
  public List<DepartmentNode> getDepartmentTree(long tenantId) {
    return get(
        builder -> builder.path("/internal/v1/tenants/{tenantId}/departments").build(tenantId),
        new ParameterizedTypeReference<>() {});
  }

  /** 列出部门成员，可选择是否含子部门。 */
  public List<DirectoryMemberView> listDepartmentMembers(
      long tenantId, long departmentId, boolean includeChildren) {
    return get(
        builder ->
            builder
                .path("/internal/v1/tenants/{tenantId}/departments/{departmentId}/members")
                .queryParam("includeChildren", includeChildren)
                .build(tenantId, departmentId),
        new ParameterizedTypeReference<>() {});
  }

  /** 按关键词/部门组合检索成员，空条件不拼入查询参数。 */
  public List<DirectoryMemberView> searchMembers(
      long tenantId, String keyword, Long departmentId, boolean includeChildren, int limit) {
    return get(
        builder -> {
          builder
              .path("/internal/v1/tenants/{tenantId}/directory/members")
              .queryParam("includeChildren", includeChildren)
              .queryParam("limit", limit);
          if (keyword != null && !keyword.isBlank()) {
            builder.queryParam("keyword", keyword);
          }
          if (departmentId != null) {
            builder.queryParam("departmentId", departmentId);
          }
          return builder.build(tenantId);
        },
        new ParameterizedTypeReference<>() {});
  }

  /** 发起 GET 请求并解析统一响应。 */
  private <T> T get(
      Function<UriBuilder, URI> uriFunction,
      ParameterizedTypeReference<ApiResponse<T>> responseType) {
    try {
      ApiResponse<T> response = restClient.get().uri(uriFunction).retrieve().body(responseType);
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
