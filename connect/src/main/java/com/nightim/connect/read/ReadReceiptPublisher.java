package com.nightim.connect.read;

import com.nightim.common.event.ReadReceiptEvent;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** 已读事件投递器。Connect 只负责校验并投递 MQ，不等待 Message 落库。 */
public interface ReadReceiptPublisher {

  /**
   * 异步投递一批已读事件。
   *
   * @return 全部发送完成后的成功条数；任一发送失败则以异常完成，客户端整批重试
   */
  CompletableFuture<Integer> publish(List<ReadReceiptEvent> events);
}
