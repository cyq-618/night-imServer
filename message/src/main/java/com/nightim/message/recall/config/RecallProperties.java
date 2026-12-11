package com.nightim.message.recall.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 撤回时间窗口配置。发送者只能撤回自己的消息；群主/管理员可撤回群内他人消息， 两者使用不同窗口，避免把群管理权限限制在过短的发送者窗口内。 */
@ConfigurationProperties(prefix = "nightim.message.recall")
public record RecallProperties(
    /** 发送者撤回窗口。 */
    Duration window,
    /** 群主/管理员撤回窗口。 */
    Duration adminWindow) {

  /** 创建撤回配置，窗口非法时填充默认值。 */
  public RecallProperties {
    if (window == null || window.isZero() || window.isNegative()) {
      window = Duration.ofMinutes(2);
    }
    if (adminWindow == null || adminWindow.isZero() || adminWindow.isNegative()) {
      adminWindow = Duration.ofHours(24);
    }
  }
}
