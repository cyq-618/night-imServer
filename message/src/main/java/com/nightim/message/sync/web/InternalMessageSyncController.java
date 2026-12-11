package com.nightim.message.sync.web;

import com.nightim.common.api.ApiResponse;
import com.nightim.message.sync.MessageSyncService;
import com.nightim.message.sync.dto.ConversationSyncView;
import com.nightim.message.sync.dto.ConversationWatermarkView;
import com.nightim.message.sync.dto.OfflineCacheView;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 设备增量同步内部接口。tenantId 与 actor memberId 来自 Gateway 解析的 access token， deviceId 同样由 Gateway 从 token
 * 注入，Message 不信任客户端自报身份。
 *
 * <p>同步游标由客户端持有；服务端只返回消息与已完整扫描到的位置，不落设备游标。
 */
@RestController
@RequestMapping("/internal/v1/tenants/{tenantId}/sync")
public class InternalMessageSyncController {

  private static final String ACTOR_MEMBER_ID_HEADER = "X-Actor-Member-Id";
  private static final String DEVICE_ID_HEADER = "X-Device-Id";

  private final MessageSyncService syncService;

  /** 创建设备增量同步控制器。 */
  public InternalMessageSyncController(MessageSyncService syncService) {
    this.syncService = syncService;
  }

  /** 当前成员所有活跃会话的权威水位，用于登录、重连与周期性检查。 */
  @GetMapping("/conversations")
  public ApiResponse<List<ConversationWatermarkView>> listWatermarks(
      @PathVariable long tenantId, @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId) {
    return ApiResponse.ok(syncService.listWatermarks(tenantId, actorMemberId));
  }

  /** 从 MySQL 权威正文做单会话增量同步，返回消息与已完整扫描到的位置。 */
  @GetMapping("/conversations/{conversationId}/messages")
  public ApiResponse<ConversationSyncView> syncConversation(
      @PathVariable long tenantId,
      @PathVariable long conversationId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId,
      @RequestParam(defaultValue = "0") long afterSeq,
      @RequestParam(required = false) Integer limit) {
    return ApiResponse.ok(
        syncService.syncConversation(tenantId, actorMemberId, conversationId, afterSeq, limit));
  }

  /** 读取设备维度离线副本作快速预览，不保证完整，权威补齐仍走会话同步。 */
  @GetMapping("/offline/conversations/{conversationId}")
  public ApiResponse<OfflineCacheView> readOffline(
      @PathVariable long tenantId,
      @PathVariable long conversationId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId,
      @RequestHeader(value = DEVICE_ID_HEADER, required = false) String deviceId,
      @RequestParam(defaultValue = "0") long afterSeq,
      @RequestParam(required = false) Integer limit) {
    return ApiResponse.ok(
        syncService.readOffline(
            tenantId, actorMemberId, deviceId, conversationId, afterSeq, limit));
  }
}
