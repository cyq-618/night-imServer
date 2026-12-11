package com.nightim.gateway.conversation;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.conversation.dto.StartSingleConversationRequest;
import com.nightim.gateway.im.CoreImClient;
import com.nightim.gateway.im.dto.ConversationDetailView;
import com.nightim.gateway.im.dto.ConversationSummaryView;
import com.nightim.gateway.read.MessageUnreadClient;
import com.nightim.gateway.read.dto.ConversationReadCursorView;
import com.nightim.gateway.read.dto.ConversationUnreadView;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 会话对外接口。会话可见性由 Core 按 tenant_id + conversation_member 校验，非成员访问返回 403。 */
@RestController
@RequestMapping("/api/v1/conversations")
public class ConversationController {

  private final CoreImClient coreImClient;
  private final MessageUnreadClient messageUnreadClient;

  /** 创建会话控制器。 */
  public ConversationController(
      CoreImClient coreImClient, MessageUnreadClient messageUnreadClient) {
    this.coreImClient = coreImClient;
    this.messageUnreadClient = messageUnreadClient;
  }

  /** 发起或复用与对端成员的单聊会话，返回会话详情。 */
  @PostMapping("/single")
  public ApiResponse<ConversationDetailView> startSingle(
      @Valid @RequestBody StartSingleConversationRequest request) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(
        coreImClient.startSingleConversation(
            context.tenantId(), context.memberId(), request.peerMemberId()));
  }

  /** 列出当前成员可见的会话摘要，并合并 Message 返回的未读数与红点状态。 未读查询失败只降级为无未读，不影响会话列表。 */
  @GetMapping
  public ApiResponse<List<ConversationSummaryView>> list() {
    AuthContext context = AuthContextHolder.require();
    List<ConversationSummaryView> conversations =
        coreImClient.listConversations(context.tenantId(), context.memberId());
    Map<Long, ConversationUnreadView> unreadByConversation =
        messageUnreadClient.listUnread(context.tenantId(), context.memberId()).stream()
            .collect(
                Collectors.toMap(
                    ConversationUnreadView::conversationId,
                    Function.identity(),
                    (left, right) -> left));
    return ApiResponse.ok(
        conversations.stream()
            .map(
                conversation -> {
                  ConversationUnreadView unread =
                      unreadByConversation.get(conversation.conversationId());
                  return unread == null
                      ? conversation
                      : conversation.withUnread(unread.unreadCount(), unread.hasUnread());
                })
            .toList());
  }

  /** 把整个会话标记为已读，水位推进到当前最新 seq；新到达的消息仍算未读。 */
  @PostMapping("/{conversationId}/read")
  public ApiResponse<ConversationReadCursorView> markRead(@PathVariable long conversationId) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(
        messageUnreadClient.markRead(context.tenantId(), context.memberId(), conversationId));
  }

  /** 查询会话详情；非成员访问由 Core 返回 403。 */
  @GetMapping("/{conversationId}")
  public ApiResponse<ConversationDetailView> get(@PathVariable long conversationId) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(
        coreImClient.getConversation(context.tenantId(), context.memberId(), conversationId));
  }
}
