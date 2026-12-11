package com.nightim.message.attachment.storage;

/** 对象存储预签名边界。只生成 URL，不代理上传/下载流量，也不在 Message 内缓存文件内容。 */
public interface AttachmentStorage {

  /** 生成客户端直传用的 PUT 预签名 URL；Content-Type 参与签名，客户端必须原样带上。 */
  String presignUpload(String storageKey, String contentType);

  /** 生成短期下载 URL；下载响应强制为附件，避免浏览器直接内联渲染不可信内容。 */
  String presignDownload(String storageKey, String fileName);
}
