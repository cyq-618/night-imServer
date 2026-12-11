package com.nightim.gateway.recall;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.recall.dto.RecallResultView;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 消息撤回对外接口。成员身份只取 access token； 仅发送者本人、时间窗口、幂等与并发撤回由 Message 校验。 */
@RestController
@RequestMapping("/api/v1/messages")
public class MessageRecallController {

  private final MessageRecallClient recallClient;

  /** 创建消息撤回控制器。 */
  public MessageRecallController(MessageRecallClient recallClient) {
    this.recallClient = recallClient;
  }

  /** 撤回指定消息；仅发送者本人或群管理员在时间窗口内可撤回，重复撤回幂等。 */
  @PostMapping("/{messageId}/recall")
  public ApiResponse<RecallResultView> recall(@PathVariable String messageId) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(recallClient.recall(context.tenantId(), context.memberId(), messageId));
  }
}
