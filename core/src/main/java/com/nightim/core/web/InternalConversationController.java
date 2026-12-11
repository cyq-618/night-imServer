package com.nightim.core.web;

import com.nightim.common.api.ApiResponse;
import com.nightim.core.conversation.dto.ConversationDetailView;
import com.nightim.core.conversation.dto.ConversationSummaryView;
import com.nightim.core.conversation.dto.StartSingleConversationRequest;
import com.nightim.core.conversation.service.ConversationService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 会话内部接口。tenantId 与操作者 memberId 都来自 Gateway 从 access token 解析的身份上下文。 */
@RestController
@RequestMapping("/internal/v1/tenants/{tenantId}/conversations")
public class InternalConversationController {

  private static final String ACTOR_MEMBER_ID_HEADER = "X-Actor-Member-Id";

  private final ConversationService conversationService;

  /** 创建会话内部接口控制器。 */
  public InternalConversationController(ConversationService conversationService) {
    this.conversationService = conversationService;
  }

  /** 发起单聊，若会话已存在则返回原会话。 */
  @PostMapping("/single")
  public ApiResponse<ConversationDetailView> startSingle(
      @PathVariable long tenantId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId,
      @RequestBody StartSingleConversationRequest request) {
    return ApiResponse.ok(
        conversationService.getOrCreateSingle(tenantId, actorMemberId, request.peerMemberId()));
  }

  /** 查询我的会话列表。 */
  @GetMapping
  public ApiResponse<List<ConversationSummaryView>> list(
      @PathVariable long tenantId, @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId) {
    return ApiResponse.ok(conversationService.list(tenantId, actorMemberId));
  }

  /** 查询单个会话详情与成员。 */
  @GetMapping("/{conversationId}")
  public ApiResponse<ConversationDetailView> get(
      @PathVariable long tenantId,
      @PathVariable long conversationId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId) {
    return ApiResponse.ok(conversationService.get(tenantId, actorMemberId, conversationId));
  }
}
