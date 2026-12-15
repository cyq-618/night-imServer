package com.nightim.gateway.im;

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
import com.nightim.gateway.im.dto.ConversationDetailView;
import com.nightim.gateway.im.dto.ConversationSummaryView;
import com.nightim.gateway.im.dto.GroupDetailView;
import com.nightim.gateway.im.dto.GroupSummaryView;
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
 * 调用 Core 群组/会话内部接口。身份上下文由 Gateway 从 access token 解析后通过 X-Actor-Member-Id 传给 Core，Core
 * 负责同租户与群成员权限校验。
 */
@Component
public class CoreImClient {

  private static final String ACTOR_MEMBER_ID_HEADER = "X-Actor-Member-Id";

  private final RestClient restClient;
  private final ObjectMapper objectMapper;

  /** 创建群组/会话内部客户端。 */
  public CoreImClient(
      AuthProperties properties, ObjectMapper objectMapper, ServiceInstanceSelector selector) {
    this.restClient =
        InternalRestClients.create(properties.coreBaseUrl(), selector, NacosServices.MESSAGE);
    this.objectMapper = objectMapper;
  }

  /** 列出操作者所在群组。 */
  public List<GroupSummaryView> listGroups(long tenantId, long actorMemberId) {
    return get(
        actorMemberId,
        builder -> builder.path("/internal/v1/tenants/{tenantId}/groups").build(tenantId),
        new ParameterizedTypeReference<>() {});
  }

  /** 查询群组详情，成员权限由 Core 校验。 */
  public GroupDetailView getGroup(long tenantId, long actorMemberId, long groupId) {
    return get(
        actorMemberId,
        builder ->
            builder
                .path("/internal/v1/tenants/{tenantId}/groups/{groupId}")
                .build(tenantId, groupId),
        new ParameterizedTypeReference<>() {});
  }

  /** 创建群组并返回详情。 */
  public GroupDetailView createGroup(
      long tenantId, long actorMemberId, String name, List<Long> memberIds) {
    return post(
        actorMemberId,
        builder -> builder.path("/internal/v1/tenants/{tenantId}/groups").build(tenantId),
        new CreateGroupPayload(name, memberIds),
        new ParameterizedTypeReference<>() {});
  }

  /** 批量添加群成员。 */
  public GroupDetailView addGroupMembers(
      long tenantId, long actorMemberId, long groupId, List<Long> memberIds) {
    return post(
        actorMemberId,
        builder ->
            builder
                .path("/internal/v1/tenants/{tenantId}/groups/{groupId}/members")
                .build(tenantId, groupId),
        new AddMembersPayload(memberIds),
        new ParameterizedTypeReference<>() {});
  }

  /** 移除指定群成员。 */
  public GroupDetailView removeGroupMember(
      long tenantId, long actorMemberId, long groupId, long memberId) {
    return delete(
        actorMemberId,
        builder ->
            builder
                .path("/internal/v1/tenants/{tenantId}/groups/{groupId}/members/{memberId}")
                .build(tenantId, groupId, memberId),
        new ParameterizedTypeReference<>() {});
  }

  /** 变更群成员角色。 */
  public GroupDetailView changeGroupMemberRole(
      long tenantId, long actorMemberId, long groupId, long memberId, String role) {
    return patch(
        actorMemberId,
        builder ->
            builder
                .path("/internal/v1/tenants/{tenantId}/groups/{groupId}/members/{memberId}/role")
                .build(tenantId, groupId, memberId),
        new ChangeRolePayload(role),
        new ParameterizedTypeReference<>() {});
  }

  /** 操作者退出群组。 */
  public void leaveGroup(long tenantId, long actorMemberId, long groupId) {
    postVoid(
        actorMemberId,
        builder ->
            builder
                .path("/internal/v1/tenants/{tenantId}/groups/{groupId}/leave")
                .build(tenantId, groupId));
  }

  /** 解散群组，通常仅群主可操作。 */
  public void dismissGroup(long tenantId, long actorMemberId, long groupId) {
    deleteVoid(
        actorMemberId,
        builder ->
            builder
                .path("/internal/v1/tenants/{tenantId}/groups/{groupId}")
                .build(tenantId, groupId));
  }

  /** 发起或复用单聊会话。 */
  public ConversationDetailView startSingleConversation(
      long tenantId, long actorMemberId, Long peerMemberId) {
    return post(
        actorMemberId,
        builder ->
            builder.path("/internal/v1/tenants/{tenantId}/conversations/single").build(tenantId),
        new StartSinglePayload(peerMemberId),
        new ParameterizedTypeReference<>() {});
  }

  /** 列出操作者参与的会话。 */
  public List<ConversationSummaryView> listConversations(long tenantId, long actorMemberId) {
    return get(
        actorMemberId,
        builder -> builder.path("/internal/v1/tenants/{tenantId}/conversations").build(tenantId),
        new ParameterizedTypeReference<>() {});
  }

  /** 查询会话详情，成员资格由 Core 校验。 */
  public ConversationDetailView getConversation(
      long tenantId, long actorMemberId, long conversationId) {
    return get(
        actorMemberId,
        builder ->
            builder
                .path("/internal/v1/tenants/{tenantId}/conversations/{conversationId}")
                .build(tenantId, conversationId),
        new ParameterizedTypeReference<>() {});
  }

  /** 透传操作者身份执行 GET；4xx 解析远端错误码，连接异常降级为 50301。 */
  private <T> T get(
      long actorMemberId,
      Function<UriBuilder, URI> uriFunction,
      ParameterizedTypeReference<ApiResponse<T>> responseType) {
    try {
      ApiResponse<T> response =
          restClient
              .get()
              .uri(uriFunction)
              .header(ACTOR_MEMBER_ID_HEADER, String.valueOf(actorMemberId))
              .retrieve()
              .body(responseType);
      return requireData(response);
    } catch (RestClientResponseException e) {
      throw toBusinessException(e);
    } catch (RestClientException e) {
      throw unavailable(e);
    }
  }

  /** 透传操作者身份执行 POST，错误映射与 GET 一致。 */
  private <T> T post(
      long actorMemberId,
      Function<UriBuilder, URI> uriFunction,
      Object body,
      ParameterizedTypeReference<ApiResponse<T>> responseType) {
    try {
      ApiResponse<T> response =
          restClient
              .post()
              .uri(uriFunction)
              .header(ACTOR_MEMBER_ID_HEADER, String.valueOf(actorMemberId))
              .body(body)
              .retrieve()
              .body(responseType);
      return requireData(response);
    } catch (RestClientResponseException e) {
      throw toBusinessException(e);
    } catch (RestClientException e) {
      throw unavailable(e);
    }
  }

  /** 透传操作者身份执行 PATCH，用于成员角色等局部更新。 */
  private <T> T patch(
      long actorMemberId,
      Function<UriBuilder, URI> uriFunction,
      Object body,
      ParameterizedTypeReference<ApiResponse<T>> responseType) {
    try {
      ApiResponse<T> response =
          restClient
              .patch()
              .uri(uriFunction)
              .header(ACTOR_MEMBER_ID_HEADER, String.valueOf(actorMemberId))
              .body(body)
              .retrieve()
              .body(responseType);
      return requireData(response);
    } catch (RestClientResponseException e) {
      throw toBusinessException(e);
    } catch (RestClientException e) {
      throw unavailable(e);
    }
  }

  /** 透传操作者身份执行 DELETE 并解析返回体。 */
  private <T> T delete(
      long actorMemberId,
      Function<UriBuilder, URI> uriFunction,
      ParameterizedTypeReference<ApiResponse<T>> responseType) {
    try {
      ApiResponse<T> response =
          restClient
              .delete()
              .uri(uriFunction)
              .header(ACTOR_MEMBER_ID_HEADER, String.valueOf(actorMemberId))
              .retrieve()
              .body(responseType);
      return requireData(response);
    } catch (RestClientResponseException e) {
      throw toBusinessException(e);
    } catch (RestClientException e) {
      throw unavailable(e);
    }
  }

  /** 透传操作者身份执行 POST（无返回体）。 */
  private void postVoid(long actorMemberId, Function<UriBuilder, URI> uriFunction) {
    try {
      ApiResponse<Void> response =
          restClient
              .post()
              .uri(uriFunction)
              .header(ACTOR_MEMBER_ID_HEADER, String.valueOf(actorMemberId))
              .retrieve()
              .body(new ParameterizedTypeReference<>() {});
      requireSuccess(response);
    } catch (RestClientResponseException e) {
      throw toBusinessException(e);
    } catch (RestClientException e) {
      throw unavailable(e);
    }
  }

  /** 透传操作者身份执行 DELETE（无返回体）。 */
  private void deleteVoid(long actorMemberId, Function<UriBuilder, URI> uriFunction) {
    try {
      ApiResponse<Void> response =
          restClient
              .delete()
              .uri(uriFunction)
              .header(ACTOR_MEMBER_ID_HEADER, String.valueOf(actorMemberId))
              .retrieve()
              .body(new ParameterizedTypeReference<>() {});
      requireSuccess(response);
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

  /** 校验响应成功，数据体可为空。 */
  private static void requireSuccess(ApiResponse<?> response) {
    if (response == null || !response.success()) {
      throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE);
    }
  }

  /** 构造服务不可用异常。 */
  private static BusinessException unavailable(RestClientException e) {
    return new BusinessException(
        CommonErrorCode.SERVICE_UNAVAILABLE, CommonErrorCode.SERVICE_UNAVAILABLE.message(), e);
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

  /** 建群请求体。 */
  private record CreateGroupPayload(
      /** 群名称。 */
      String name,
      /** 初始成员 ID。 */
      List<Long> memberIds) {}

  /** 添加成员请求体。 */
  private record AddMembersPayload(
      /** 成员 ID 列表。 */
      List<Long> memberIds) {}

  /** 变更角色请求体。 */
  private record ChangeRolePayload(
      /** 目标角色。 */
      String role) {}

  /** 发起单聊请求体。 */
  private record StartSinglePayload(
      /** 对方成员 ID。 */
      Long peerMemberId) {}

  /** 承载远端返回的错误码。 */
  private record RemoteErrorCode(
      /** 错误码。 */
      int code,
      /** 错误提示。 */
      String message)
      implements ErrorCode {}
}
