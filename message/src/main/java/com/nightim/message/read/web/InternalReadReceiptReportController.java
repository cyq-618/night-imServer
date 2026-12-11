package com.nightim.message.read.web;

import com.nightim.common.api.ApiResponse;
import com.nightim.message.read.dto.ReadReceiptItem;
import com.nightim.message.read.dto.ReadReceiptReportRequest;
import com.nightim.message.read.dto.ReadReceiptReportResult;
import com.nightim.message.read.service.ReadReceiptService;
import java.util.List;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 已读上报内部接口。actor 身份由 Gateway 从 access token 注入； 会话成员资格、消息归属、跳过发送者本人等校验全部在 ReadReceiptService 内完成。
 */
@RestController
@RequestMapping("/internal/v1/tenants/{tenantId}/conversations/{conversationId}/read-receipts")
public class InternalReadReceiptReportController {

  private static final String ACTOR_MEMBER_ID_HEADER = "X-Actor-Member-Id";

  private final ReadReceiptService readReceiptService;

  /** 创建已读上报控制器。 */
  public InternalReadReceiptReportController(ReadReceiptService readReceiptService) {
    this.readReceiptService = readReceiptService;
  }

  /** 批量上报已读；过滤非法项、跨会话与发送者本人后幂等落库，重复上报不覆盖首次时间。 */
  @PostMapping
  public ApiResponse<ReadReceiptReportResult> report(
      @PathVariable long tenantId,
      @PathVariable String conversationId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId,
      @RequestBody(required = false) ReadReceiptReportRequest request) {
    List<ReadReceiptItem> items =
        request == null || request.items() == null ? List.of() : request.items();
    return ApiResponse.ok(
        readReceiptService.report(tenantId, actorMemberId, conversationId, items));
  }
}
