package com.nightim.dispatch.offline;

import com.nightim.common.offline.OfflineMessage;
import java.util.List;

/** 设备维度离线副本存储。副本是可丢缓存，可从 im_message 回源重建； 写入失败不得打断实时推送与 MQ 消费。 */
public interface OfflineMessageStore {

  /** 追加一条离线副本。同一 device + conversation + seq 幂等覆盖。 */
  void append(long tenantId, long memberId, String deviceId, OfflineMessage message);

  default boolean batched() {
    return false;
  }

  default List<OfflineCopy.Result> appendBatch(List<OfflineCopy> requests) {
    throw new UnsupportedOperationException("batch writes disabled");
  }

  /** 按 conversation + seq 删除已确认收到的离线副本，返回实际删除条数。 */
  long delete(long tenantId, long memberId, String deviceId, long conversationId, List<Long> seqs);
}
