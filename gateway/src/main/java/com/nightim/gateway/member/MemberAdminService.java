package com.nightim.gateway.member;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.CoreIdentityClient;
import com.nightim.gateway.auth.mapper.UserSessionMapper;
import com.nightim.gateway.member.dto.MemberStatusView;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 租户成员停用/离职管理。成员资料不删除，状态变更后立即撤销该租户下的刷新会话。 access token 受 30 分钟有效期约束，不做逐请求撤销；WebSocket
 * 重连鉴权会重新校验成员状态。
 */
@Service
public class MemberAdminService {

  private static final Logger log = LoggerFactory.getLogger(MemberAdminService.class);
  private static final Set<String> ADMIN_ROLES = Set.of("OWNER", "ADMIN");
  private static final Set<String> MEMBER_STATUSES = Set.of("ACTIVE", "DISABLED", "LEFT");

  private final CoreIdentityClient coreIdentityClient;
  private final UserSessionMapper sessionMapper;
  private final Clock clock;

  /** 创建成员管理服务。 */
  public MemberAdminService(
      CoreIdentityClient coreIdentityClient, UserSessionMapper sessionMapper, Clock clock) {
    this.coreIdentityClient = coreIdentityClient;
    this.sessionMapper = sessionMapper;
    this.clock = clock;
  }

  /** 校验操作者角色与目标状态后同步 Core；非 ACTIVE 状态立即撤销该租户刷新会话。 */
  public MemberStatusView changeStatus(AuthContext operator, long memberId, String targetStatus) {
    if (operator.roles().stream().noneMatch(ADMIN_ROLES::contains)) {
      log.warn(
          "Member change rejected: non-admin, tenantId={}, operatorMemberId={}, targetMemberId={}",
          operator.tenantId(),
          operator.memberId(),
          memberId);
      throw new BusinessException(CommonErrorCode.FORBIDDEN);
    }
    String target = normalizeStatus(targetStatus);
    if (memberId == operator.memberId() && !"ACTIVE".equals(target)) {
      // 避免管理员把自己禁用/离职后无法再进入租户。
      throw new BusinessException(CommonErrorCode.FORBIDDEN, "不能禁用或移除自己的成员身份");
    }
    CoreIdentityClient.MemberStatusDto result =
        coreIdentityClient.changeMemberStatus(operator.tenantId(), memberId, target);
    if (!"ACTIVE".equals(target)) {
      sessionMapper.revokeByUserAndTenant(
          result.userId(), operator.tenantId(), LocalDateTime.now(clock));
    }
    // 审计表 operation_audit_log 尚未设计，先以结构化日志记录管理员操作。
    log.info(
        "Member status changed: tenantId={}, memberId={}, userId={}, status={}->{}, operatorMemberId={}",
        operator.tenantId(),
        result.memberId(),
        result.userId(),
        result.previousStatus(),
        result.status(),
        operator.memberId());
    return new MemberStatusView(result.memberId(), result.status());
  }

  /** 规范化并校验成员状态，非法值统一报参数错误。 */
  private static String normalizeStatus(String status) {
    if (status == null) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    String normalized = status.trim().toUpperCase(Locale.ROOT);
    if (!MEMBER_STATUSES.contains(normalized)) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    return normalized;
  }
}
