package com.nightim.message.attachment.storage;

import com.nightim.message.attachment.config.AttachmentProperties;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/** S3 兼容对象存储（MinIO / AWS S3）的预签名实现。预签名是纯本地计算， 启动与发凭证都不依赖对象存储在线；真实上传失败由客户端重试或重新申请凭证。 */
public class S3AttachmentStorage implements AttachmentStorage {

  private final S3Presigner presigner;
  private final AttachmentProperties properties;

  /** 创建 S3 预签名存储。 */
  public S3AttachmentStorage(S3Presigner presigner, AttachmentProperties properties) {
    this.presigner = presigner;
    this.properties = properties;
  }

  /** 生成 PUT 预签名 URL；Content-Type 参与签名，客户端上传时必须原样携带。 */
  @Override
  public String presignUpload(String storageKey, String contentType) {
    PutObjectRequest request =
        PutObjectRequest.builder()
            .bucket(properties.bucket())
            .key(storageKey)
            .contentType(contentType)
            .build();
    return presigner
        .presignPutObject(
            builder -> builder.signatureDuration(properties.uploadTtl()).putObjectRequest(request))
        .url()
        .toString();
  }

  /** 生成短期下载 URL；带文件名时按 RFC 5987 编码 Content-Disposition，避免中文乱码。 */
  @Override
  public String presignDownload(String storageKey, String fileName) {
    GetObjectRequest.Builder request =
        GetObjectRequest.builder().bucket(properties.bucket()).key(storageKey);
    if (fileName != null && !fileName.isBlank()) {
      // filename* 按 RFC 5987 编码，避免中文/空格文件名破坏响应头。
      request.responseContentDisposition("attachment; filename*=UTF-8''" + encode(fileName));
    }
    return presigner
        .presignGetObject(
            builder ->
                builder
                    .signatureDuration(properties.downloadTtl())
                    .getObjectRequest(request.build()))
        .url()
        .toString();
  }

  /** 按 RFC 5987 编码文件名，空格替换为 %20。 */
  private static String encode(String fileName) {
    return URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
  }
}
