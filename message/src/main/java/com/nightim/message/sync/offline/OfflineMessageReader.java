package com.nightim.message.sync.offline;

import com.nightim.common.offline.OfflineMessage;
import java.util.List;

/** 设备维度离线副本的只读入口。离线副本由 Dispatch 写入、Connect 的 CLIENT_ACK 删除； 本接口只做重连后的快速预览，不能替代 im_message 权威回源。 */
public interface OfflineMessageReader {

  /** 读取指定设备在该会话中 seq 大于 afterSeq 的离线副本，按 seq 升序，最多 limit 条。 */
  List<OfflineMessage> read(
      long tenantId, long memberId, String deviceId, long conversationId, long afterSeq, int limit);
}
