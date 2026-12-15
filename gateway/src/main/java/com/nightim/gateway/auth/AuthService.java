package com.nightim.gateway.auth;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.nightim.common.error.BusinessException;
import com.nightim.gateway.auth.CoreIdentityClient.MembershipDto;
import com.nightim.gateway.auth.dto.LoginRequest;
import com.nightim.gateway.auth.dto.SelectTenantRequest;
import com.nightim.gateway.auth.dto.TenantSummary;
import com.nightim.gateway.auth.dto.TokenResponse;
import com.nightim.gateway.auth.entity.UserAccount;
import com.nightim.gateway.auth.entity.UserCredential;
import com.nightim.gateway.auth.entity.UserDevice;
import com.nightim.gateway.auth.entity.UserSession;
import com.nightim.gateway.auth.mapper.UserAccountMapper;
import com.nightim.gateway.auth.mapper.UserCredentialMapper;
import com.nightim.gateway.auth.mapper.UserDeviceMapper;
import com.nightim.gateway.auth.mapper.UserSessionMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** 登录、多租户选择、刷新令牌轮换与撤销。 数据库写操作保持短事务；Core 调用与数据库写入不在同一事务内，遵守“事务内不做网络调用”。 */
@Service
public class AuthService {

  private static final String ACCOUNT_ACTIVE = "ACTIVE";
  private static final SecureRandom SECURE_RANDOM = new SecureRandom();

  private final UserAccountMapper accountMapper;
  private final UserCredentialMapper credentialMapper;
  private final UserSessionMapper sessionMapper;
  private final UserDeviceMapper deviceMapper;
  private final CoreIdentityClient coreIdentityClient;
  private final JwtService jwtService;
  private final PasswordEncoder passwordEncoder;
  private final AuthProperties properties;
  private final Clock clock;
  private final String dummyPasswordHash;

  /** 创建认证服务并预生成哑密码哈希。 */
  public AuthService(
      UserAccountMapper accountMapper,
      UserCredentialMapper credentialMapper,
      UserSessionMapper sessionMapper,
      UserDeviceMapper deviceMapper,
      CoreIdentityClient coreIdentityClient,
      JwtService jwtService,
      PasswordEncoder passwordEncoder,
      AuthProperties properties,
      Clock clock) {
    this.accountMapper = accountMapper;
    this.credentialMapper = credentialMapper;
    this.sessionMapper = sessionMapper;
    this.deviceMapper = deviceMapper;
    this.coreIdentityClient = coreIdentityClient;
    this.jwtService = jwtService;
    this.passwordEncoder = passwordEncoder;
    this.properties = properties;
    this.clock = clock;
    // 账号不存在时也跑一次 BCrypt，降低按响应时间枚举账号的可能。
    this.dummyPasswordHash = passwordEncoder.encode(UUID.randomUUID().toString());
  }

  /** 校验密码后查 Core 成员关系；无租户报错，多租户返回选择令牌，单租户直接签发 token。 */
  public TokenResponse login(LoginRequest request) {
    UserAccount account = authenticate(request.username(), request.password());
    List<MembershipDto> memberships = coreIdentityClient.listMemberships(account.getId());
    if (memberships.isEmpty()) {
      throw new BusinessException(AuthErrorCode.NO_TENANT_MEMBERSHIP);
    }
    if (memberships.size() == 1) {
      return authenticateWithTenant(
          account.getId(), memberships.get(0), request.deviceId(), request.platform());
    }
    List<TenantSummary> tenants = memberships.stream().map(TenantSummary::from).toList();
    String selectionToken = jwtService.issueSelectionToken(account.getId());
    return TokenResponse.selectionRequired(
        selectionToken, properties.jwt().selectionTtl().toSeconds(), tenants);
  }

  /** 解析选择令牌后核验目标租户成员资格，成功才签发该租户的 token。 */
  public TokenResponse selectTenant(SelectTenantRequest request) {
    long userId = jwtService.parseSelectionToken(request.selectionToken());
    MembershipDto membership =
        coreIdentityClient.listMemberships(userId).stream()
            .filter(m -> m.tenantId() == request.tenantId())
            .findFirst()
            .orElseThrow(() -> new BusinessException(AuthErrorCode.TENANT_NOT_ACCESSIBLE));
    return authenticateWithTenant(userId, membership, request.deviceId(), request.platform());
  }

  /** 刷新令牌轮换：旧会话条件撤销，新会话沿用同一 family。 已撤销 token 再次出现视为重放，撤销整个 family。 */
  public TokenResponse refresh(String refreshToken) {
    String tokenHash = sha256(refreshToken);
    UserSession session =
        sessionMapper.selectOne(
            Wrappers.<UserSession>lambdaQuery().eq(UserSession::getRefreshTokenHash, tokenHash));
    if (session == null) {
      throw new BusinessException(AuthErrorCode.REFRESH_TOKEN_INVALID);
    }
    LocalDateTime now = LocalDateTime.now(clock);
    if (session.getRevokedAt() != null) {
      sessionMapper.revokeFamily(session.getFamilyId(), now);
      throw new BusinessException(AuthErrorCode.REFRESH_TOKEN_REUSED);
    }
    if (!session.getExpiresAt().isAfter(now)) {
      throw new BusinessException(AuthErrorCode.REFRESH_TOKEN_INVALID);
    }
    // 先做 Core 成员校验（网络调用）：失败时旧 token 尚未撤销，客户端可安全重试，不会因 Core 抖动被烧掉整个 family。
    MembershipDto membership =
        coreIdentityClient.listMemberships(session.getUserId()).stream()
            .filter(m -> m.memberId() == session.getTenantMemberId())
            .findFirst()
            .orElseThrow(() -> new BusinessException(AuthErrorCode.TENANT_NOT_ACCESSIBLE));
    if (sessionMapper.revokeIfActive(session.getId(), now) == 0) {
      sessionMapper.revokeFamily(session.getFamilyId(), now);
      throw new BusinessException(AuthErrorCode.REFRESH_TOKEN_REUSED);
    }
    String newRefreshToken =
        issueSession(session.getUserId(), membership, session.getDeviceId(), session.getFamilyId());
    return authenticated(session.getUserId(), newRefreshToken, membership, session.getDeviceId());
  }

  /** 撤销刷新令牌对应会话；令牌不存在时静默返回，保持幂等。 */
  public void logout(String refreshToken) {
    UserSession session =
        sessionMapper.selectOne(
            Wrappers.<UserSession>lambdaQuery()
                .eq(UserSession::getRefreshTokenHash, sha256(refreshToken)));
    if (session != null) {
      sessionMapper.revokeIfActive(session.getId(), LocalDateTime.now(clock));
    }
  }

  /** 校验账号密码与状态；账号不存在也跑一次哈希，避免按响应时间枚举账号。 */
  private UserAccount authenticate(String username, String rawPassword) {
    UserAccount account =
        accountMapper.selectOne(
            Wrappers.<UserAccount>lambdaQuery().eq(UserAccount::getUsername, username));
    UserCredential credential =
        account == null ? null : credentialMapper.selectById(account.getId());
    boolean matched =
        credential != null && passwordEncoder.matches(rawPassword, credential.getPasswordHash());
    if (!matched) {
      if (account == null) {
        passwordEncoder.matches(rawPassword, dummyPasswordHash);
      }
      throw new BusinessException(AuthErrorCode.INVALID_CREDENTIALS);
    }
    if (!ACCOUNT_ACTIVE.equals(account.getStatus())) {
      throw new BusinessException(AuthErrorCode.ACCOUNT_DISABLED);
    }
    return account;
  }

  /** 注册设备并新建令牌家族，返回该租户的完整 token 响应。 */
  private TokenResponse authenticateWithTenant(
      long userId, MembershipDto membership, String deviceId, String platform) {
    registerDevice(userId, deviceId, platform);
    String refreshToken = issueSession(userId, membership, deviceId, UUID.randomUUID().toString());
    return authenticated(userId, refreshToken, membership, deviceId);
  }

  /** 用已确定的租户成员签发访问令牌并返回响应。 */
  private TokenResponse authenticated(
      long userId, String refreshToken, MembershipDto membership, String deviceId) {
    String accessToken =
        jwtService.issueAccessToken(
            userId, membership.tenantId(), membership.memberId(), deviceId, membership.roles());
    return TokenResponse.authenticated(
        accessToken,
        refreshToken,
        properties.jwt().accessTtl().toSeconds(),
        TenantSummary.from(membership));
  }

  /** 新建刷新令牌会话并入库。 */
  private String issueSession(
      long userId, MembershipDto membership, String deviceId, String familyId) {
    String refreshToken = newRefreshToken();
    UserSession session = new UserSession();
    session.setUserId(userId);
    session.setTenantId(membership.tenantId());
    session.setTenantMemberId(membership.memberId());
    session.setDeviceId(deviceId);
    session.setRefreshTokenHash(sha256(refreshToken));
    session.setFamilyId(familyId);
    session.setExpiresAt(LocalDateTime.now(clock).plus(properties.jwt().refreshTtl()));
    sessionMapper.insert(session);
    return refreshToken;
  }

  /** 注册或更新设备活跃时间；并发注册撞唯一键时回退为更新，避免 check-then-insert 竞态导致的偶发 500。 */
  private void registerDevice(long userId, String deviceId, String platform) {
    LocalDateTime now = LocalDateTime.now(clock);
    UserDevice device = new UserDevice();
    device.setUserId(userId);
    device.setDeviceId(deviceId);
    device.setPlatform(platform);
    device.setLastActiveAt(now);
    try {
      deviceMapper.insert(device);
    } catch (DuplicateKeyException e) {
      // uk_user_device(user_id, device_id) 冲突：并发登录已抢先注册，回退为更新平台与活跃时间。
      deviceMapper.update(
          null,
          Wrappers.<UserDevice>lambdaUpdate()
              .eq(UserDevice::getUserId, userId)
              .eq(UserDevice::getDeviceId, deviceId)
              .set(UserDevice::getPlatform, platform)
              .set(UserDevice::getLastActiveAt, now));
    }
  }

  /** 生成 URL 安全的随机刷新令牌。 */
  private static String newRefreshToken() {
    byte[] bytes = new byte[32];
    SECURE_RANDOM.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  /** 计算 SHA-256 十六进制摘要。 */
  private static String sha256(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
  }
}
