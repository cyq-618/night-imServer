package com.nightim.message.attachment.storage;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;

/** 未配置对象存储凭证时的显式降级：附件接口返回 50301，文本消息与已读回执不受影响。 */
public class UnavailableAttachmentStorage implements AttachmentStorage {

  /** 未配置存储，统一抛出 50301。 */
  @Override
  public String presignUpload(String storageKey, String contentType) {
    throw unavailable();
  }

  /** 未配置存储，统一抛出 50301。 */
  @Override
  public String presignDownload(String storageKey, String fileName) {
    throw unavailable();
  }

  /** 构造对象存储未配置异常。 */
  private static BusinessException unavailable() {
    return new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "对象存储未配置");
  }
}
