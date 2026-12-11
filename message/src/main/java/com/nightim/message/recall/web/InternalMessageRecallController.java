package com.nightim.message.recall.web;

import com.nightim.common.api.ApiResponse;
import com.nightim.message.recall.dto.RecallResultView;
import com.nightim.message.recall.dto.RecallSyncView;
import com.nightim.message.recall.service.MessageRecallService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 撤回与撤回同步补偿内部接口。actor 身份由 Gateway 从 access token 注入； 是否发送者、时间窗口、会话成员资格全部在 Message 校验。 */
@RestController
@RequestMapping("/internal/v1/tenants/{tenantId}")
public class InternalMessageRecallController {

  private static final String ACTOR_MEMBER_ID_HEADER = "X-Actor-Member-Id";

  private final MessageRecallService recallService;

  /** 创建撤回内部接口控制器。 */
  public InternalMessageRecallController(MessageRecallService recallService) {
    this.recallService = recallService;
  }

  /** 撤回单条消息；是否发送者、群角色与时间窗口在 Message 内校验。 */
  @PostMapping("/messages/{messageId}/recall")
  public ApiResponse<RecallResultView> recall(
      @PathVariable long tenantId,
      @PathVariable String messageId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId) {
    return ApiResponse.ok(recallService.recall(tenantId, actorMemberId, messageId));
  }

  /** 撤回补偿同步：按 recalledAt 升序分页，同毫秒边界可能重复返回，客户端按 messageId 幂等。 */
  @GetMapping("/sync/conversations/{conversationId}/recalls")
  public ApiResponse<RecallSyncView> listRecalls(
      @PathVariable long tenantId,
      @PathVariable long conversationId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId,
      @RequestParam(defaultValue = "0") long afterRecalledAt,
      @RequestParam(required = false) Integer limit) {
    return ApiResponse.ok(
        recallService.listRecalls(tenantId, actorMemberId, conversationId, afterRecalledAt, limit));
  }
}
