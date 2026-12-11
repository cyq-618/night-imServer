package com.nightim.connect.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class JwtVerifierTest {

  private static final String ISSUER = "night-im";
  private static final String AUDIENCE = "night-im-client";

  private static KeyPair keyPair;
  private static JwtVerifier verifier;

  @BeforeAll
  static void setUp() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    keyPair = generator.generateKeyPair();
    verifier = new JwtVerifier((RSAPublicKey) keyPair.getPublic(), ISSUER, AUDIENCE, 60);
  }

  @Test
  void verifiesAccessTokenAndReadsIdentity() throws Exception {
    String token = accessToken(Instant.now().plusSeconds(600), ISSUER, 1L, 11L, "dev-1");

    ConnectionIdentity identity = verifier.verify(token);

    assertThat(identity.userId()).isEqualTo(7L);
    assertThat(identity.tenantId()).isEqualTo(1L);
    assertThat(identity.memberId()).isEqualTo(11L);
    assertThat(identity.deviceId()).isEqualTo("dev-1");
    assertThat(identity.roles()).containsExactly("ADMIN");
  }

  @Test
  void rejectsExpiredToken() throws Exception {
    String token = accessToken(Instant.now().minusSeconds(120), ISSUER, 1L, 11L, "dev-1");

    assertThatThrownBy(() -> verifier.verify(token))
        .isInstanceOf(BusinessException.class)
        .extracting(ex -> ((BusinessException) ex).errorCode())
        .isEqualTo(CommonErrorCode.TOKEN_EXPIRED);
  }

  @Test
  void rejectsWrongIssuer() throws Exception {
    String token = accessToken(Instant.now().plusSeconds(600), "other-issuer", 1L, 11L, "dev-1");

    assertThatThrownBy(() -> verifier.verify(token))
        .isInstanceOf(BusinessException.class)
        .extracting(ex -> ((BusinessException) ex).errorCode())
        .isEqualTo(CommonErrorCode.INVALID_TOKEN);
  }

  @Test
  void rejectsMissingTenantClaim() throws Exception {
    JWTClaimsSet claims = claims(Instant.now().plusSeconds(600), ISSUER).build();
    String token = sign(claims);

    assertThatThrownBy(() -> verifier.verify(token))
        .isInstanceOf(BusinessException.class)
        .extracting(ex -> ((BusinessException) ex).errorCode())
        .isEqualTo(CommonErrorCode.INVALID_TOKEN);
  }

  @Test
  void rejectsTokenSignedByAnotherKey() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    KeyPair other = generator.generateKeyPair();
    JWTClaimsSet claims =
        claims(Instant.now().plusSeconds(600), ISSUER)
            .claim("tenant_id", 1L)
            .claim("member_id", 11L)
            .claim("device_id", "dev-1")
            .build();
    SignedJWT jwt =
        new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("other").build(), claims);
    jwt.sign(new RSASSASigner((RSAPrivateKey) other.getPrivate()));

    assertThatThrownBy(() -> verifier.verify(jwt.serialize()))
        .isInstanceOf(BusinessException.class)
        .extracting(ex -> ((BusinessException) ex).errorCode())
        .isEqualTo(CommonErrorCode.INVALID_TOKEN);
  }

  @Test
  void rejectsTenantSelectionToken() throws Exception {
    JWTClaimsSet claims =
        new JWTClaimsSet.Builder()
            .issuer(ISSUER)
            .audience(AUDIENCE)
            .subject("7")
            .issueTime(new Date())
            .expirationTime(Date.from(Instant.now().plusSeconds(600)))
            .jwtID(UUID.randomUUID().toString())
            .claim("type", "tenant_selection")
            .build();

    assertThatThrownBy(() -> verifier.verify(sign(claims)))
        .isInstanceOf(BusinessException.class)
        .extracting(ex -> ((BusinessException) ex).errorCode())
        .isEqualTo(CommonErrorCode.INVALID_TOKEN);
  }

  private static String accessToken(
      Instant expiration, String issuer, long tenantId, long memberId, String deviceId)
      throws Exception {
    return sign(
        claims(expiration, issuer)
            .claim("tenant_id", tenantId)
            .claim("member_id", memberId)
            .claim("device_id", deviceId)
            .claim("roles", List.of("ADMIN"))
            .build());
  }

  private static JWTClaimsSet.Builder claims(Instant expiration, String issuer) {
    return new JWTClaimsSet.Builder()
        .issuer(issuer)
        .audience(AUDIENCE)
        .subject("7")
        .issueTime(new Date())
        .expirationTime(Date.from(expiration))
        .jwtID(UUID.randomUUID().toString())
        .claim("type", "access");
  }

  private static String sign(JWTClaimsSet claims) throws Exception {
    SignedJWT jwt =
        new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims);
    jwt.sign(new RSASSASigner((RSAPrivateKey) keyPair.getPrivate()));
    return jwt.serialize();
  }
}
