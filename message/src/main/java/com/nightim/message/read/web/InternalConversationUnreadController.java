package com.nightim.message.read.web;

import com.nightim.common.api.ApiResponse;
import com.nightim.message.read.dto.ConversationReadCursorView;
import com.nightim.message.read.dto.ConversationUnreadView;
import com.nightim.message.read.service.ConversationReadCursorService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 会话未读内部接口。actor 身份由 Gateway 从 access token 注入， Message 只返回当前成员可见会话的水位，不跨租户。 */
@RestController
@RequestMapping("/internal/v1/tenants/{tenantId}")
public class InternalConversationUnreadController {

  private static final String ACTOR_MEMBER_ID_HEADER = "X-Actor-Member-Id";

  private final ConversationReadCursorService readCursorService;

  /** 创建未读内部控制器。 */
  public InternalConversationUnreadController(ConversationReadCursorService readCursorService) {
    this.readCursorService = readCursorService;
  }

  /** 查询当前成员所有活跃会话的未读数与红点状态。 */
  @GetMapping("/unread")
  public ApiResponse<List<ConversationUnreadView>> listUnread(
      @PathVariable long tenantId, @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId) {
    return ApiResponse.ok(readCursorService.listUnread(tenantId, actorMemberId));
  }

  /** 把整个会话标记为已读：水位推进到当前 last_seq，不改变逐消息已读事实。 */
  @PostMapping("/conversations/{conversationId}/read")
  public ApiResponse<ConversationReadCursorView> markRead(
      @PathVariable long tenantId,
      @PathVariable long conversationId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId) {
    return ApiResponse.ok(readCursorService.markRead(tenantId, actorMemberId, conversationId));
  }
}
