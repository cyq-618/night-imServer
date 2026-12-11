package com.nightim.message.attachment.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 附件对象存储配置。附件内容只走预签名 URL 直传/直下，不经过 Message 进程； 未配置 access-key / secret-key 时附件接口显式返回
 * 50301，文本消息链路不受影响。
 */
@ConfigurationProperties(prefix = "nightim.message.attachment")
public record AttachmentProperties(
    /** 对象存储地址。 */
    String endpoint,
    /** 区域。 */
    String region,
    /** 访问密钥 ID。 */
    String accessKey,
    /** 访问密钥。 */
    String secretKey,
    /** 存储桶名。 */
    String bucket,
    /** 是否按 path-style 访问。 */
    boolean pathStyle,
    /** 上传凭证有效期。 */
    Duration uploadTtl,
    /** 下载链接有效期。 */
    Duration downloadTtl,
    /** 单文件大小上限。 */
    long maxFileSize) {

  /** 创建附件配置，未配置项填充默认值。 */
  public AttachmentProperties {
    if (endpoint == null || endpoint.isBlank()) {
      endpoint = "http://127.0.0.1:9000";
    }
    if (region == null || region.isBlank()) {
      region = "us-east-1";
    }
    if (bucket == null || bucket.isBlank()) {
      bucket = "night-im-attachments";
    }
    if (uploadTtl == null || uploadTtl.isZero() || uploadTtl.isNegative()) {
      uploadTtl = Duration.ofMinutes(15);
    }
    if (downloadTtl == null || downloadTtl.isZero() || downloadTtl.isNegative()) {
      downloadTtl = Duration.ofMinutes(10);
    }
    if (maxFileSize <= 0) {
      maxFileSize = 100L * 1024 * 1024;
    }
  }

  /** 判断是否配置了访问密钥。 */
  public boolean configured() {
    return accessKey != null && !accessKey.isBlank() && secretKey != null && !secretKey.isBlank();
  }
}
