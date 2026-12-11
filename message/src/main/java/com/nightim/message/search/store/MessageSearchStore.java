package com.nightim.message.search.store;

import com.nightim.message.search.dto.BulkIndexResult;
import com.nightim.message.search.dto.MessageSearchDocument;
import com.nightim.message.search.dto.MessageSearchPage;
import com.nightim.message.search.dto.MessageSearchQuery;
import java.util.List;

/** 搜索索引是派生数据，不是权威存储。写入失败只影响搜索可见性， 不能回滚消息事务，也不能阻断 MQ 投递。 */
public interface MessageSearchStore {

  /** 判断搜索存储当前是否可用。 */
  boolean available();

  /** 写入或覆盖单条消息文档。 */
  void index(MessageSearchDocument document);

  /** 把文档标记为已撤回并清空正文与附件字段。 */
  void markRecalled(long tenantId, String messageUuid, long recalledAt);

  /** 批量写入文档，返回成功与失败条数。 */
  BulkIndexResult bulkIndex(List<MessageSearchDocument> documents);

  /** 按已过滤的条件分页搜索。 */
  MessageSearchPage search(MessageSearchQuery query);
}
