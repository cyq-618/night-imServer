package com.nightim.connect.auth;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.connect.config.ConnectProperties;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Date;
import java.util.List;

/**
 * 本地验签 Gateway 签发的 access token。claims 与 Gateway JwtService 保持一致： tenant_id / member_id /
 * device_id，不接受客户端自报身份。
 */
public final class JwtVerifier {

  private static final String CLAIM_TYPE = "type";
  private static final String TYPE_ACCESS = "access";

  private final RSAPublicKey publicKey;
  private final String issuer;
  private final String audience;
  private final long clockSkewMillis;

  /** 用公钥与校验参数创建验签器。 */
  public JwtVerifier(
      RSAPublicKey publicKey, String issuer, String audience, long clockSkewSeconds) {
    this.publicKey = publicKey;
    this.issuer = issuer;
    this.audience = audience;
    this.clockSkewMillis = clockSkewSeconds * 1000L;
  }

  /** 从 PEM 公钥文件加载验签器，加载失败直接抛异常导致启动失败。 */
  public static JwtVerifier fromPem(ConnectProperties.Auth auth) {
    try {
      String content =
          Files.readString(Path.of(auth.publicKeyPath()))
              .replace("-----BEGIN PUBLIC KEY-----", "")
              .replace("-----END PUBLIC KEY-----", "")
              .replaceAll("\\s", "");
      RSAPublicKey key =
          (RSAPublicKey)
              KeyFactory.getInstance("RSA")
                  .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(content)));
      return new JwtVerifier(key, auth.issuer(), auth.audience(), auth.clockSkewSeconds());
    } catch (Exception e) {
      throw new IllegalStateException("JWT 公钥加载失败：" + auth.publicKeyPath(), e);
    }
  }

  /** 校验签名、issuer/audience/type、有效期与必要 claims，失败抛业务异常。 */
  public ConnectionIdentity verify(String token) {
    if (token == null || token.isBlank()) {
      throw invalidToken(null);
    }
    try {
      SignedJWT jwt = SignedJWT.parse(token);
      if (!jwt.verify(new RSASSAVerifier(publicKey))) {
        throw invalidToken(null);
      }
      JWTClaimsSet claims = jwt.getJWTClaimsSet();
      List<String> tokenAudience = claims.getAudience();
      if (!TYPE_ACCESS.equals(claims.getStringClaim(CLAIM_TYPE))
          || !issuer.equals(claims.getIssuer())
          || tokenAudience == null
          || !tokenAudience.contains(audience)
          || claims.getIssueTime() == null
          || claims.getJWTID() == null
          || claims.getJWTID().isBlank()) {
        throw invalidToken(null);
      }
      Date expiration = claims.getExpirationTime();
      if (expiration == null) {
        throw invalidToken(null);
      }
      if (expiration.getTime() + clockSkewMillis < System.currentTimeMillis()) {
        throw new BusinessException(CommonErrorCode.TOKEN_EXPIRED);
      }
      String subject = claims.getSubject();
      if (subject == null) {
        throw invalidToken(null);
      }
      long userId = Long.parseLong(subject);
      Long tenantId = claims.getLongClaim("tenant_id");
      Long memberId = claims.getLongClaim("member_id");
      String deviceId = claims.getStringClaim("device_id");
      if (userId <= 0
          || tenantId == null
          || tenantId <= 0
          || memberId == null
          || memberId <= 0
          || deviceId == null
          || deviceId.isBlank()) {
        throw invalidToken(null);
      }
      List<String> roles = claims.getStringListClaim("roles");
      return new ConnectionIdentity(
          userId, tenantId, memberId, deviceId, roles == null ? List.of() : roles);
    } catch (BusinessException e) {
      throw e;
    } catch (Exception e) {
      throw invalidToken(e);
    }
  }

  /** 构造无效 token 业务异常，可选携带原始原因。 */
  private static BusinessException invalidToken(Throwable cause) {
    return new BusinessException(
        CommonErrorCode.INVALID_TOKEN, CommonErrorCode.INVALID_TOKEN.message(), cause);
  }
}
