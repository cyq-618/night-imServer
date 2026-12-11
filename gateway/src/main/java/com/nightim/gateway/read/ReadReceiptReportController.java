package com.nightim.gateway.read;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.read.dto.ReadReceiptReportRequest;
import com.nightim.gateway.read.dto.ReadReceiptReportResult;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 已读上报对外接口。成员身份只取 access token； 会话成员资格、消息归属与幂等落库由 Message 校验。 */
@RestController
@RequestMapping("/api/v1/conversations")
public class ReadReceiptReportController {

  private final MessageReadReceiptClient readReceiptClient;

  /** 创建已读上报控制器。 */
  public ReadReceiptReportController(MessageReadReceiptClient readReceiptClient) {
    this.readReceiptClient = readReceiptClient;
  }

  /** 批量上报会话内已读消息；空请求体按空列表处理，重复上报幂等不覆盖首次时间。 */
  @PostMapping("/{conversationId}/read-receipts")
  public ApiResponse<ReadReceiptReportResult> report(
      @PathVariable long conversationId,
      @RequestBody(required = false) ReadReceiptReportRequest request) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(
        readReceiptClient.reportReadReceipts(
            context.tenantId(), context.memberId(), conversationId, request));
  }
}
