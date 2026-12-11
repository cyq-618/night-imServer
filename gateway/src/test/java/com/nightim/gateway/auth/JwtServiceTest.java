package com.nightim.gateway.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nimbusds.jwt.SignedJWT;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JwtServiceTest {

  private static AuthProperties properties() {
    return new AuthProperties(
        "http://127.0.0.1:8083",
        new AuthProperties.Jwt(
            "src/test/resources/jwt/jwt-private.pem",
            "src/test/resources/jwt/jwt-public.pem",
            "night-im",
            "night-im-client",
            Duration.ofMinutes(30),
            Duration.ofDays(7),
            Duration.ofMinutes(5)));
  }

  private final JwtService jwtService =
      new JwtService(new JwtKeyProvider(properties()), properties(), Clock.systemDefaultZone());

  @Test
  void accessTokenCarriesTenantIdentity() throws Exception {
    String token = jwtService.issueAccessToken(7L, 1L, 11L, "device-1", List.of("ADMIN"));

    SignedJWT jwt = SignedJWT.parse(token);

    assertThat(jwt.getJWTClaimsSet().getSubject()).isEqualTo("7");
    assertThat(jwt.getJWTClaimsSet().getLongClaim("tenant_id")).isEqualTo(1L);
    assertThat(jwt.getJWTClaimsSet().getLongClaim("member_id")).isEqualTo(11L);
    assertThat(jwt.getJWTClaimsSet().getStringClaim("device_id")).isEqualTo("device-1");
    assertThat(jwt.getJWTClaimsSet().getStringListClaim("roles")).containsExactly("ADMIN");
    assertThat(jwt.getJWTClaimsSet().getStringClaim("type")).isEqualTo("access");
  }

  @Test
  void selectionTokenRoundTrip() {
    String token = jwtService.issueSelectionToken(7L);

    assertThat(jwtService.parseSelectionToken(token)).isEqualTo(7L);
  }

  @Test
  void tamperedTokenIsRejected() {
    String token = jwtService.issueSelectionToken(7L);
    String tampered = token.substring(0, token.length() - 2) + "xx";

    assertThatThrownBy(() -> jwtService.parseSelectionToken(tampered))
        .isInstanceOf(BusinessException.class);
  }

  @Test
  void accessTokenParsesBackToContext() {
    String token = jwtService.issueAccessToken(7L, 1L, 11L, "device-1", List.of("ADMIN"));

    AuthContext context = jwtService.parseAccessToken(token);

    assertThat(context.userId()).isEqualTo(7L);
    assertThat(context.tenantId()).isEqualTo(1L);
    assertThat(context.memberId()).isEqualTo(11L);
    assertThat(context.deviceId()).isEqualTo("device-1");
    assertThat(context.roles()).containsExactly("ADMIN");
  }

  @Test
  void expiredAccessTokenIsRejected() {
    AuthProperties props = properties();
    JwtService issuer =
        new JwtService(
            new JwtKeyProvider(props),
            props,
            Clock.fixed(Instant.parse("2026-11-30T00:00:00Z"), ZoneId.of("UTC")));
    String token = issuer.issueAccessToken(1L, 1L, 1L, "device-1", List.of());

    JwtService validator =
        new JwtService(
            new JwtKeyProvider(props),
            props,
            Clock.fixed(Instant.parse("2026-11-30T00:31:00Z"), ZoneId.of("UTC")));

    assertThatThrownBy(() -> validator.parseAccessToken(token))
        .isInstanceOf(BusinessException.class)
        .extracting(ex -> ((BusinessException) ex).errorCode())
        .isEqualTo(CommonErrorCode.TOKEN_EXPIRED);
  }

  @Test
  void selectionTokenCannotBeUsedAsAccessToken() {
    String token = jwtService.issueSelectionToken(1L);

    assertThatThrownBy(() -> jwtService.parseAccessToken(token))
        .isInstanceOf(BusinessException.class)
        .extracting(ex -> ((BusinessException) ex).errorCode())
        .isEqualTo(CommonErrorCode.INVALID_TOKEN);
  }

  @Test
  void jwksExposesPublicKeyOnly() {
    Map<String, Object> jwks = jwtService.jwks();

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> keys = (List<Map<String, Object>>) jwks.get("keys");
    assertThat(keys).hasSize(1);
    assertThat(keys.get(0).get("kty")).isEqualTo("RSA");
    assertThat(keys.get(0).get("d")).isNull();
  }
}
