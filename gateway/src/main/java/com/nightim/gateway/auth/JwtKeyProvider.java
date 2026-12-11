package com.nightim.gateway.auth;

import com.nimbusds.jose.util.Base64URL;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import org.springframework.stereotype.Component;

/** 启动时加载 RS256 密钥，密钥缺失直接失败，不生成隐式临时密钥。 */
@Component
public class JwtKeyProvider {

  private final RSAPrivateKey privateKey;
  private final RSAPublicKey publicKey;
  private final String keyId;

  /** 加载并校验 RS256 私钥与公钥。 */
  public JwtKeyProvider(AuthProperties properties) {
    AuthProperties.Jwt jwt = properties.jwt();
    if (jwt == null || isBlank(jwt.privateKeyPath()) || isBlank(jwt.publicKeyPath())) {
      throw new IllegalStateException(
          "JWT 密钥未配置：请设置 NIGHT_IM_JWT_PRIVATE_KEY_PATH 与 NIGHT_IM_JWT_PUBLIC_KEY_PATH");
    }
    try {
      KeyFactory keyFactory = KeyFactory.getInstance("RSA");
      this.privateKey =
          (RSAPrivateKey)
              keyFactory.generatePrivate(new PKCS8EncodedKeySpec(readPem(jwt.privateKeyPath())));
      this.publicKey =
          (RSAPublicKey)
              keyFactory.generatePublic(new X509EncodedKeySpec(readPem(jwt.publicKeyPath())));
      this.keyId =
          Base64URL.encode(MessageDigest.getInstance("SHA-256").digest(publicKey.getEncoded()))
              .toString()
              .substring(0, 16);
    } catch (Exception e) {
      throw new IllegalStateException("JWT 密钥加载失败", e);
    }
  }

  /** 判断字符串是否为空白。 */
  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }

  /** 读取 PEM 并去掉 BEGIN/END 与空白后做 Base64 解码。 */
  private static byte[] readPem(String path) throws IOException {
    String content =
        Files.readString(Path.of(path))
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replaceAll("\\s", "");
    return Base64.getDecoder().decode(content);
  }

  /** 获取 RSA 私钥。 */
  public RSAPrivateKey privateKey() {
    return privateKey;
  }

  /** 获取 RSA 公钥。 */
  public RSAPublicKey publicKey() {
    return publicKey;
  }

  /** 获取密钥 ID。 */
  public String keyId() {
    return keyId;
  }
}
