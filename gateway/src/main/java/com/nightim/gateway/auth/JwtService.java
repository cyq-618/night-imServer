package com.nightim.gateway.auth;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class JwtService {

  private static final String CLAIM_TYPE = "type";
  private static final String TYPE_ACCESS = "access";
  private static final String TYPE_TENANT_SELECTION = "tenant_selection";

  private final JwtKeyProvider keys;
  private final AuthProperties properties;
  private final Clock clock;

  /** 创建 JWT 签发与解析服务。 */
  public JwtService(JwtKeyProvider keys, AuthProperties properties, Clock clock) {
    this.keys = keys;
    this.properties = properties;
    this.clock = clock;
  }

  /** 签发 RS256 access token，租户、成员、设备与角色全部写入签名声明。 */
  public String issueAccessToken(
      long userId, long tenantId, long memberId, String deviceId, List<String> roles) {
    Instant now = clock.instant();
    JWTClaimsSet claims =
        new JWTClaimsSet.Builder()
            .issuer(properties.jwt().issuer())
            .audience(properties.jwt().audience())
            .subject(Long.toString(userId))
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plus(properties.jwt().accessTtl())))
            .jwtID(UUID.randomUUID().toString())
            .claim(CLAIM_TYPE, TYPE_ACCESS)
            .claim("tenant_id", tenantId)
            .claim("member_id", memberId)
            .claim("device_id", deviceId)
            .claim("roles", roles == null ? List.of() : roles)
            .build();
    return sign(claims);
  }

  /** 签发仅用于多租户选择的短期 token，不含租户身份。 */
  public String issueSelectionToken(long userId) {
    Instant now = clock.instant();
    JWTClaimsSet claims =
        new JWTClaimsSet.Builder()
            .issuer(properties.jwt().issuer())
            .audience(properties.jwt().audience())
            .subject(Long.toString(userId))
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plus(properties.jwt().selectionTtl())))
            .jwtID(UUID.randomUUID().toString())
            .claim(CLAIM_TYPE, TYPE_TENANT_SELECTION)
            .build();
    return sign(claims);
  }

  /** 校验租户选择 token，返回 user_id。签名、类型、issuer、audience、过期时间全部校验。 */
  public long parseSelectionToken(String token) {
    try {
      SignedJWT jwt = SignedJWT.parse(token);
      if (!jwt.verify(new RSASSAVerifier(keys.publicKey()))) {
        throw invalidSelectionToken(null);
      }
      JWTClaimsSet claims = jwt.getJWTClaimsSet();
      List<String> audience = claims.getAudience();
      if (!TYPE_TENANT_SELECTION.equals(claims.getStringClaim(CLAIM_TYPE))
          || !properties.jwt().issuer().equals(claims.getIssuer())
          || audience == null
          || !audience.contains(properties.jwt().audience())
          || claims.getExpirationTime() == null
          || claims.getExpirationTime().before(Date.from(clock.instant()))) {
        throw invalidSelectionToken(null);
      }
      return Long.parseLong(claims.getSubject());
    } catch (BusinessException e) {
      throw e;
    } catch (Exception e) {
      throw invalidSelectionToken(e);
    }
  }

  /** 校验 access token 并还原租户身份。租户、成员、角色全部以签名 token 为准。 */
  public AuthContext parseAccessToken(String token) {
    try {
      SignedJWT jwt = SignedJWT.parse(token);
      if (!jwt.verify(new RSASSAVerifier(keys.publicKey()))) {
        throw invalidAccessToken(null);
      }
      JWTClaimsSet claims = jwt.getJWTClaimsSet();
      List<String> audience = claims.getAudience();
      if (!TYPE_ACCESS.equals(claims.getStringClaim(CLAIM_TYPE))
          || !properties.jwt().issuer().equals(claims.getIssuer())
          || audience == null
          || !audience.contains(properties.jwt().audience())
          || claims.getExpirationTime() == null) {
        throw invalidAccessToken(null);
      }
      if (claims.getExpirationTime().before(Date.from(clock.instant()))) {
        throw new BusinessException(CommonErrorCode.TOKEN_EXPIRED);
      }
      Long tenantId = claims.getLongClaim("tenant_id");
      Long memberId = claims.getLongClaim("member_id");
      if (tenantId == null || memberId == null) {
        throw invalidAccessToken(null);
      }
      return new AuthContext(
          Long.parseLong(claims.getSubject()),
          tenantId,
          memberId,
          claims.getStringClaim("device_id"),
          claims.getStringListClaim("roles") == null
              ? List.of()
              : claims.getStringListClaim("roles"));
    } catch (BusinessException e) {
      throw e;
    } catch (Exception e) {
      throw invalidAccessToken(e);
    }
  }

  /** 输出只含公钥的 JWKS 文档，供 Connect 等验签方拉取。 */
  public Map<String, Object> jwks() {
    RSAKey rsaKey =
        new RSAKey.Builder(keys.publicKey())
            .keyID(keys.keyId())
            .keyUse(KeyUse.SIGNATURE)
            .algorithm(JWSAlgorithm.RS256)
            .build();
    return new JWKSet(rsaKey).toJSONObject();
  }

  /** 用私钥签名并序列化 JWT；签名异常按内部状态错误抛出。 */
  private String sign(JWTClaimsSet claims) {
    try {
      SignedJWT jwt =
          new SignedJWT(
              new JWSHeader.Builder(JWSAlgorithm.RS256)
                  .keyID(keys.keyId())
                  .type(JOSEObjectType.JWT)
                  .build(),
              claims);
      jwt.sign(new RSASSASigner(keys.privateKey()));
      return jwt.serialize();
    } catch (Exception e) {
      throw new IllegalStateException("JWT 签发失败", e);
    }
  }

  /** 构造租户选择凭证无效异常。 */
  private static BusinessException invalidSelectionToken(Throwable cause) {
    return new BusinessException(
        AuthErrorCode.SELECTION_TOKEN_INVALID,
        AuthErrorCode.SELECTION_TOKEN_INVALID.message(),
        cause);
  }

  /** 构造访问令牌无效异常。 */
  private static BusinessException invalidAccessToken(Throwable cause) {
    return new BusinessException(
        CommonErrorCode.INVALID_TOKEN, CommonErrorCode.INVALID_TOKEN.message(), cause);
  }
}
