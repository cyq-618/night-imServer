package com.nightim.message.search.store;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.message.search.dto.BulkIndexResult;
import com.nightim.message.search.dto.MessageSearchDocument;
import com.nightim.message.search.dto.MessageSearchPage;
import com.nightim.message.search.dto.MessageSearchQuery;
import java.util.List;

/** 未启用 ES 时的占位实现：索引写入全部忽略，查询明确返回 50301， 避免调用方误以为搜索成功但结果为空。 */
public class DisabledMessageSearchStore implements MessageSearchStore {

  /** 搜索关闭，始终不可用。 */
  @Override
  public boolean available() {
    return false;
  }

  /** 搜索关闭时忽略索引写入。 */
  @Override
  public void index(MessageSearchDocument document) {
    // 搜索关闭时不需要派生索引。
  }

  /** 搜索关闭时忽略撤回更新。 */
  @Override
  public void markRecalled(long tenantId, String messageUuid, long recalledAt) {
    // 搜索关闭时不需要派生索引。
  }

  /** 搜索关闭时全部计为失败。 */
  @Override
  public BulkIndexResult bulkIndex(List<MessageSearchDocument> documents) {
    return new BulkIndexResult(0, documents.size());
  }

  /** 搜索关闭时直接返回 50301。 */
  @Override
  public MessageSearchPage search(MessageSearchQuery query) {
    throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "搜索服务未启用", null);
  }
}
