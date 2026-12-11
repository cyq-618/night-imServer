package com.nightim.common.util;

/** 日志脱敏工具。日志中禁止出现完整手机号、token 等敏感信息。 */
public final class SensitiveDataMasker {

  private static final String MASK = "****";

  /** 创建脱敏工具。 */
  private SensitiveDataMasker() {}

  /** 按长度分段脱敏手机号，空值原样返回。 */
  public static String maskPhone(String phone) {
    if (phone == null || phone.isEmpty()) {
      return phone;
    }
    if (phone.length() <= 7) {
      return "***";
    }
    if (phone.length() <= 10) {
      return phone.substring(0, 2) + MASK + phone.substring(phone.length() - 2);
    }
    return phone.substring(0, 3) + MASK + phone.substring(phone.length() - 4);
  }

  /** 保留 token 首尾各 4 位、其余脱敏，空值原样返回。 */
  public static String maskToken(String token) {
    if (token == null || token.isEmpty()) {
      return token;
    }
    if (token.length() <= 12) {
      return "***";
    }
    return token.substring(0, 4) + MASK + token.substring(token.length() - 4);
  }
}
