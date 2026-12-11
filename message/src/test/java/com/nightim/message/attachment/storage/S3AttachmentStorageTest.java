package com.nightim.message.attachment.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.message.attachment.config.AttachmentProperties;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/** 用真实 S3Presigner 离线生成 URL：验证 endpoint / path-style / TTL 与下载响应头编码， 不连接对象存储（当前开发机没有 MinIO 实例）。 */
class S3AttachmentStorageTest {

  private final AttachmentProperties properties =
      new AttachmentProperties(
          "http://127.0.0.1:9000",
          "us-east-1",
          "minioadmin",
          "minioadmin",
          "night-im-attachments",
          true,
          Duration.ofMinutes(15),
          Duration.ofMinutes(10),
          100L * 1024 * 1024);

  private final S3Presigner presigner =
      S3Presigner.builder()
          .endpointOverride(URI.create(properties.endpoint()))
          .region(Region.of(properties.region()))
          .credentialsProvider(
              StaticCredentialsProvider.create(
                  AwsBasicCredentials.create(properties.accessKey(), properties.secretKey())))
          .serviceConfiguration(
              S3Configuration.builder().pathStyleAccessEnabled(properties.pathStyle()).build())
          .build();

  private final S3AttachmentStorage storage = new S3AttachmentStorage(presigner, properties);

  @AfterEach
  void tearDown() {
    presigner.close();
  }

  @Test
  void presignsUploadUrlWithPathStyleBucketAndTtl() {
    String url = storage.presignUpload("attachments/1/file-1", "image/png");

    assertThat(url).startsWith("http://127.0.0.1:9000/night-im-attachments/attachments/1/file-1");
    assertThat(url).contains("X-Amz-Expires=900");
    assertThat(url).contains("X-Amz-Signature=");
  }

  @Test
  void presignsDownloadUrlWithEncodedAttachmentDisposition() {
    String url = storage.presignDownload("attachments/1/file-1", "报表 2026.pdf");

    assertThat(url).contains("X-Amz-Expires=600");
    assertThat(url).contains("response-content-disposition=");
    // 响应头按 RFC 5987 编码文件名；S3 SDK 再对整个查询值做一次 URL 编码。
    assertThat(url).contains("attachment%3B%20filename%2A%3DUTF-8%27%27");
    assertThat(url).contains("2026.pdf");
  }
}
