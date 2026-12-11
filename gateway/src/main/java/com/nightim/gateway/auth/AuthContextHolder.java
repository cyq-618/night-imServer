package com.nightim.gateway.auth;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;

/** 请求级身份上下文。过滤器必须在 finally 中清理，避免线程池复用导致租户串号。 */
public final class AuthContextHolder {

  private static final ThreadLocal<AuthContext> CONTEXT = new ThreadLocal<>();

  /** 私有构造器，禁止实例化。 */
  private AuthContextHolder() {}

  /** 绑定当前线程的请求身份。 */
  public static void set(AuthContext context) {
    CONTEXT.set(context);
  }

  /** 获取当前线程的请求身份，可能为空。 */
  public static AuthContext get() {
    return CONTEXT.get();
  }

  /** 取当前请求身份，缺失直接报未认证，避免静默使用空租户。 */
  public static AuthContext require() {
    AuthContext context = CONTEXT.get();
    if (context == null) {
      throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
    }
    return context;
  }

  /** 清除当前线程的请求身份。 */
  public static void clear() {
    CONTEXT.remove();
  }
}
