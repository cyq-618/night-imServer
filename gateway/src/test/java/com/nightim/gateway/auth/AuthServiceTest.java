package com.nightim.gateway.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nightim.common.error.BusinessException;
import com.nightim.gateway.auth.CoreIdentityClient.MembershipDto;
import com.nightim.gateway.auth.dto.LoginRequest;
import com.nightim.gateway.auth.dto.TokenResponse;
import com.nightim.gateway.auth.entity.UserAccount;
import com.nightim.gateway.auth.entity.UserCredential;
import com.nightim.gateway.auth.entity.UserSession;
import com.nightim.gateway.auth.mapper.UserAccountMapper;
import com.nightim.gateway.auth.mapper.UserCredentialMapper;
import com.nightim.gateway.auth.mapper.UserDeviceMapper;
import com.nightim.gateway.auth.mapper.UserSessionMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

class AuthServiceTest {

  private final UserAccountMapper accountMapper = mock(UserAccountMapper.class);
  private final UserCredentialMapper credentialMapper = mock(UserCredentialMapper.class);
  private final UserSessionMapper sessionMapper = mock(UserSessionMapper.class);
  private final UserDeviceMapper deviceMapper = mock(UserDeviceMapper.class);
  private final CoreIdentityClient coreIdentityClient = mock(CoreIdentityClient.class);
  private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
  private final Clock clock =
      Clock.fixed(Instant.parse("2026-11-30T00:00:00Z"), ZoneId.of("Asia/Shanghai"));
  private final AuthProperties properties =
      new AuthProperties(
          "http://127.0.0.1:8083",
          new AuthProperties.Jwt(
              "src/test/resources/jwt/jwt-private.pem",
              "src/test/resources/jwt/jwt-public.pem",
              "night-im",
              "night-im-client",
              Duration.ofMinutes(30),
              Duration.ofDays(7),
              Duration.ofMinutes(5)));
  private final JwtService jwtService =
      new JwtService(new JwtKeyProvider(properties), properties, clock);
  private final AuthService authService =
      new AuthService(
          accountMapper,
          credentialMapper,
          sessionMapper,
          deviceMapper,
          coreIdentityClient,
          jwtService,
          passwordEncoder,
          properties,
          clock);

  @Test
  void singleTenantLoginIssuesTokens() {
    stubAccount("alice", "secret", "ACTIVE");
    when(coreIdentityClient.listMemberships(1L)).thenReturn(List.of(membership(1L, 11L)));
    when(sessionMapper.insert(any(UserSession.class))).thenReturn(1);

    TokenResponse response =
        authService.login(new LoginRequest("alice", "secret", "device-1", "WEB"));

    assertThat(response.status()).isEqualTo(TokenResponse.AUTHENTICATED);
    assertThat(response.accessToken()).isNotBlank();
    assertThat(response.refreshToken()).isNotBlank();
    assertThat(response.tenant().tenantId()).isEqualTo(1L);
    assertThat(response.tenant().roles()).containsExactly("ADMIN");
    verify(sessionMapper).insert(any(UserSession.class));
  }

  @Test
  void wrongPasswordIsRejected() {
    stubAccount("alice", "secret", "ACTIVE");

    assertThatThrownBy(
            () -> authService.login(new LoginRequest("alice", "wrong", "device-1", "WEB")))
        .isInstanceOf(BusinessException.class)
        .extracting(ex -> ((BusinessException) ex).errorCode())
        .isEqualTo(AuthErrorCode.INVALID_CREDENTIALS);
  }

  @Test
  void disabledAccountIsRejected() {
    stubAccount("alice", "secret", "DISABLED");

    assertThatThrownBy(
            () -> authService.login(new LoginRequest("alice", "secret", "device-1", "WEB")))
        .isInstanceOf(BusinessException.class)
        .extracting(ex -> ((BusinessException) ex).errorCode())
        .isEqualTo(AuthErrorCode.ACCOUNT_DISABLED);
  }

  @Test
  void multipleTenantsRequireSelection() {
    stubAccount("alice", "secret", "ACTIVE");
    when(coreIdentityClient.listMemberships(1L))
        .thenReturn(List.of(membership(1L, 11L), membership(2L, 22L)));

    TokenResponse response =
        authService.login(new LoginRequest("alice", "secret", "device-1", "WEB"));

    assertThat(response.status()).isEqualTo(TokenResponse.TENANT_SELECTION_REQUIRED);
    assertThat(response.accessToken()).isNull();
    assertThat(response.selectionToken()).isNotBlank();
    assertThat(response.tenants()).hasSize(2);
  }

  @Test
  void refreshRotatesTokenWithinSameFamily() {
    UserSession session = activeSession();
    when(sessionMapper.selectOne(any())).thenReturn(session);
    when(sessionMapper.revokeIfActive(eq(5L), any(LocalDateTime.class))).thenReturn(1);
    when(coreIdentityClient.listMemberships(1L)).thenReturn(List.of(membership(1L, 11L)));
    when(sessionMapper.insert(any(UserSession.class))).thenReturn(1);

    TokenResponse response = authService.refresh("old-token");

    assertThat(response.status()).isEqualTo(TokenResponse.AUTHENTICATED);
    assertThat(response.refreshToken()).isNotEqualTo("old-token");
    ArgumentCaptor<UserSession> captor = ArgumentCaptor.forClass(UserSession.class);
    verify(sessionMapper).insert(captor.capture());
    assertThat(captor.getValue().getFamilyId()).isEqualTo("family-1");
  }

  @Test
  void revokedRefreshTokenRevokesWholeFamily() {
    UserSession session = activeSession();
    session.setRevokedAt(LocalDateTime.now(clock).minusMinutes(1));
    when(sessionMapper.selectOne(any())).thenReturn(session);

    assertThatThrownBy(() -> authService.refresh("old-token"))
        .isInstanceOf(BusinessException.class)
        .extracting(ex -> ((BusinessException) ex).errorCode())
        .isEqualTo(AuthErrorCode.REFRESH_TOKEN_REUSED);
    verify(sessionMapper).revokeFamily(eq("family-1"), any(LocalDateTime.class));
  }

  private void stubAccount(String username, String password, String status) {
    UserAccount account = new UserAccount();
    account.setId(1L);
    account.setUsername(username);
    account.setStatus(status);
    when(accountMapper.selectOne(any())).thenReturn(account);

    UserCredential credential = new UserCredential();
    credential.setUserId(1L);
    credential.setPasswordHash(passwordEncoder.encode(password));
    when(credentialMapper.selectById(1L)).thenReturn(credential);
  }

  private UserSession activeSession() {
    UserSession session = new UserSession();
    session.setId(5L);
    session.setUserId(1L);
    session.setTenantId(1L);
    session.setTenantMemberId(11L);
    session.setDeviceId("device-1");
    session.setFamilyId("family-1");
    session.setExpiresAt(LocalDateTime.now(clock).plusDays(1));
    return session;
  }

  private static MembershipDto membership(long tenantId, long memberId) {
    return new MembershipDto(
        tenantId, "acme", "Acme", memberId, "Alice", "ACTIVE", List.of("ADMIN"));
  }
}
