package com.nightim.message.search.web;

import com.nightim.common.api.ApiResponse;
import com.nightim.message.search.dto.MessageReindexResult;
import com.nightim.message.search.dto.MessageSearchPage;
import com.nightim.message.search.dto.MessageSearchRequest;
import com.nightim.message.search.service.MessageSearchService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内部搜索入口。Gateway 从 access token 解析 actor 后通过 X-Actor-Member-Id 传入； 重建接口只在内网使用，按会话 + seq
 * 分批，不做全量一次性扫描。
 */
@RestController
@RequestMapping("/internal/v1/tenants/{tenantId}/search")
public class InternalMessageSearchController {

  private static final String ACTOR_MEMBER_ID_HEADER = "X-Actor-Member-Id";

  private final MessageSearchService searchService;

  /** 创建搜索内部接口控制器。 */
  public InternalMessageSearchController(MessageSearchService searchService) {
    this.searchService = searchService;
  }

  /** 组合条件搜索；会话范围按请求者成员关系收敛，ES 未启用或不可用返回 50301。 */
  @PostMapping("/messages")
  public ApiResponse<MessageSearchPage> search(
      @PathVariable long tenantId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId,
      @RequestBody(required = false) MessageSearchRequest request) {
    return ApiResponse.ok(searchService.search(tenantId, actorMemberId, request));
  }

  /** 按会话 + seq 分批重建历史索引；调用方靠 hasMore 循环，失败时停在本批起点可重试。 */
  @PostMapping("/reindex")
  public ApiResponse<MessageReindexResult> reindex(
      @PathVariable long tenantId,
      @RequestParam long conversationId,
      @RequestParam(required = false) Long afterSeq,
      @RequestParam(required = false) Integer limit) {
    return ApiResponse.ok(searchService.reindex(tenantId, conversationId, afterSeq, limit));
  }
}
