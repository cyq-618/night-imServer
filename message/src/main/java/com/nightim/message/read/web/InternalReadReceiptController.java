package com.nightim.message.read.web;

import com.nightim.common.api.ApiResponse;
import com.nightim.message.read.dto.ReadReceiptView;
import com.nightim.message.read.service.ReadReceiptService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 已读汇总内部查询。actor 身份由 Gateway 从 access token 注入， Message 校验请求者仍是会话成员；只返回已读人数与成员 ID，不推断未读。 */
@RestController
@RequestMapping("/internal/v1/tenants/{tenantId}/messages/{messageId}/read-receipts")
public class InternalReadReceiptController {

  private static final String ACTOR_MEMBER_ID_HEADER = "X-Actor-Member-Id";

  private final ReadReceiptService readReceiptService;

  /** 创建已读名单查询控制器。 */
  public InternalReadReceiptController(ReadReceiptService readReceiptService) {
    this.readReceiptService = readReceiptService;
  }

  /** 查询消息的已读汇总；请求者必须仍是会话成员，不返回未读成员。 */
  @GetMapping
  public ApiResponse<ReadReceiptView> list(
      @PathVariable long tenantId,
      @PathVariable String messageId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId) {
    return ApiResponse.ok(readReceiptService.list(tenantId, actorMemberId, messageId));
  }
}
