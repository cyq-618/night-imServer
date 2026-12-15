package com.nightim.gateway.search;

import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.search.dto.MessageSearchRequest;
import com.nightim.gateway.search.dto.MessageSearchResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 消息全文与附件搜索。身份只取 access token； 关键词、会话范围、发送人、类型、附件与时间过滤由请求体组合传入。 */
@RestController
@RequestMapping("/api/v1/search")
public class MessageSearchController {

  private final MessageSearchClient searchClient;

  /** 创建消息搜索控制器。 */
  public MessageSearchController(MessageSearchClient searchClient) {
    this.searchClient = searchClient;
  }

  /** 组合条件搜索消息；关键词为空时退化为按过滤条件浏览，权限由下游收敛。 */
  @PostMapping("/messages")
  public ApiResponse<MessageSearchResponse> search(
      @RequestBody(required = false) MessageSearchRequest request) {
    AuthContext context = AuthContextHolder.require();
    if (request == null) {
      // 空请求体会导致下游 RestClient.body(null) 抛 NPE，这里显式拒绝为参数错误。
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    return ApiResponse.ok(searchClient.search(context.tenantId(), context.memberId(), request));
  }
}
