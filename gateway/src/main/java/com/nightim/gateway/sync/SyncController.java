package com.nightim.gateway.sync;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.sync.dto.ConversationSyncView;
import com.nightim.gateway.sync.dto.ConversationWatermarkView;
import com.nightim.gateway.sync.dto.OfflineCacheView;
import com.nightim.gateway.sync.dto.RecallSyncView;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 设备同步对外接口。身份（含 deviceId）只取 access token 解析结果； 会话资格与消息可见性由 Message 校验，Gateway 不直接访问消息表。 */
@RestController
@RequestMapping("/api/v1/sync")
public class SyncController {

  private final MessageSyncClient messageSyncClient;

  /** 创建设备同步控制器。 */
  public SyncController(MessageSyncClient messageSyncClient) {
    this.messageSyncClient = messageSyncClient;
  }

  /** 返回该成员所有会话的同步水位，供设备比较本地游标。 */
  @GetMapping("/conversations")
  public ApiResponse<List<ConversationWatermarkView>> listWatermarks() {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(messageSyncClient.listWatermarks(context.tenantId(), context.memberId()));
  }

  /** 按 afterSeq 增量拉取会话消息；seq 允许跳号，客户端不得据此补拉。 */
  @GetMapping("/conversations/{conversationId}/messages")
  public ApiResponse<ConversationSyncView> syncConversation(
      @PathVariable long conversationId,
      @RequestParam(defaultValue = "0") long afterSeq,
      @RequestParam(required = false) Integer limit) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(
        messageSyncClient.syncConversation(
            context.tenantId(), context.memberId(), conversationId, afterSeq, limit));
  }

  /** 读取该设备的离线缓存预览；仅为可丢缓存，权威补齐仍走消息同步。 */
  @GetMapping("/offline/conversations/{conversationId}")
  public ApiResponse<OfflineCacheView> readOffline(
      @PathVariable long conversationId,
      @RequestParam(defaultValue = "0") long afterSeq,
      @RequestParam(required = false) Integer limit) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(
        messageSyncClient.readOffline(
            context.tenantId(),
            context.memberId(),
            context.deviceId(),
            conversationId,
            afterSeq,
            limit));
  }

  /** 撤回补偿：WS 实时推送失败或离线期间产生的撤回，通过此接口按 recalledAt 增量补齐。 */
  @GetMapping("/conversations/{conversationId}/recalls")
  public ApiResponse<RecallSyncView> listRecalls(
      @PathVariable long conversationId,
      @RequestParam(defaultValue = "0") long afterRecalledAt,
      @RequestParam(required = false) Integer limit) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(
        messageSyncClient.listRecalls(
            context.tenantId(), context.memberId(), conversationId, afterRecalledAt, limit));
  }
}
