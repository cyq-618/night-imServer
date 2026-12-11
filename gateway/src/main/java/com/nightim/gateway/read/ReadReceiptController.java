package com.nightim.gateway.read;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.read.dto.ReadReceiptView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 已读汇总对外接口。身份只取 access token 解析结果； 消息存在性与会话成员资格由 Message 校验，Gateway 不直接访问已读表。 */
@RestController
@RequestMapping("/api/v1/messages")
public class ReadReceiptController {

  private final MessageReadReceiptClient readReceiptClient;

  /** 创建已读汇总控制器。 */
  public ReadReceiptController(MessageReadReceiptClient readReceiptClient) {
    this.readReceiptClient = readReceiptClient;
  }

  /** 查询消息已读汇总；只返回已读人数与成员 ID，未读名单因缺少成员快照不提供。 */
  @GetMapping("/{messageId}/read-receipts")
  public ApiResponse<ReadReceiptView> list(@PathVariable String messageId) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(
        readReceiptClient.listReadReceipts(context.tenantId(), context.memberId(), messageId));
  }
}
