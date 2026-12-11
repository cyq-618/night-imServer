package com.nightim.message.sync;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** 增量同步分页与离线快速路径开关。服务端不保存设备游标，游标由客户端按 device_id + conversation_id 持有并持久化后再推进。 */
@ConfigurationProperties(prefix = "nightim.message.sync")
public record MessageSyncProperties(
    /** 默认分页大小。 */
    int defaultPageSize,
    /** 最大分页大小。 */
    int maxPageSize,
    /** 是否启用离线缓存读。 */
    boolean offlineCacheEnabled) {

  /** 创建同步配置，分页参数非法时填充默认值。 */
  public MessageSyncProperties {
    if (defaultPageSize <= 0) {
      defaultPageSize = 100;
    }
    if (maxPageSize <= 0) {
      maxPageSize = 200;
    }
    if (defaultPageSize > maxPageSize) {
      defaultPageSize = maxPageSize;
    }
  }
}
