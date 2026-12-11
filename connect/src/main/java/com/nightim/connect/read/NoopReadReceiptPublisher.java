package com.nightim.connect.read;

import com.nightim.common.event.ReadReceiptEvent;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** MQ 关闭时的空实现：直接确认并丢弃，仅用于本地开发。 生产环境必须开启 MQ，否则已读名单不会落库（客户端会认为已上报成功）。 */
public class NoopReadReceiptPublisher implements ReadReceiptPublisher {

  /** 直接确认整批，调用方据此回 READ_RECEIPT_ACK。 */
  @Override
  public CompletableFuture<Integer> publish(List<ReadReceiptEvent> events) {
    return CompletableFuture.completedFuture(events.size());
  }
}
