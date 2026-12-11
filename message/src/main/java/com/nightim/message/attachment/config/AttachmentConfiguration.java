package com.nightim.message.attachment.config;

import com.nightim.message.attachment.storage.AttachmentStorage;
import com.nightim.message.attachment.storage.S3AttachmentStorage;
import com.nightim.message.attachment.storage.UnavailableAttachmentStorage;
import java.net.URI;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * 附件预签名装配。没有凭证时不创建 S3Presigner，避免开发机因缺少对象存储无法启动； 此时附件接口由 UnavailableAttachmentStorage 统一返回 50301。
 */
@Configuration
@EnableConfigurationProperties(AttachmentProperties.class)
public class AttachmentConfiguration {

  /** 按是否配置密钥装配 S3 附件存储，缺失时回退 50301 实现。 */
  @Bean
  public AttachmentStorage attachmentStorage(AttachmentProperties properties) {
    if (!properties.configured()) {
      return new UnavailableAttachmentStorage();
    }
    S3Presigner presigner =
        S3Presigner.builder()
            .endpointOverride(URI.create(properties.endpoint()))
            .region(Region.of(properties.region()))
            .credentialsProvider(
                StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(properties.accessKey(), properties.secretKey())))
            .serviceConfiguration(
                S3Configuration.builder()
                    // MinIO 默认按 path-style 访问；AWS S3 可关掉。
                    .pathStyleAccessEnabled(properties.pathStyle())
                    .build())
            .build();
    return new S3AttachmentStorage(presigner, properties);
  }
}
