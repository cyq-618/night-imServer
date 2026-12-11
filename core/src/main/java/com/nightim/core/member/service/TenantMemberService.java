package com.nightim.core.member.service;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.core.error.CoreErrorCode;
import com.nightim.core.member.dto.MemberStatusView;
import com.nightim.core.member.dto.MembershipView;
import com.nightim.core.member.entity.TenantMember;
import com.nightim.core.member.mapper.TenantMemberMapper;
import com.nightim.core.member.mapper.TenantMemberRoleMapper;
import com.nightim.core.member.mapper.row.MemberRoleRow;
import com.nightim.core.member.mapper.row.MembershipRow;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

@Service
public class TenantMemberService {

  private static final Set<String> MEMBER_STATUSES = Set.of("ACTIVE", "DISABLED", "LEFT");

  private final TenantMemberMapper tenantMemberMapper;
  private final TenantMemberRoleMapper tenantMemberRoleMapper;

  /** 创建成员服务。 */
  public TenantMemberService(
      TenantMemberMapper tenantMemberMapper, TenantMemberRoleMapper tenantMemberRoleMapper) {
    this.tenantMemberMapper = tenantMemberMapper;
    this.tenantMemberRoleMapper = tenantMemberRoleMapper;
  }

  /**
   * 成员状态机：ACTIVE 可禁用或离职，DISABLED 可启用或离职；LEFT 为终态，重新入职流程待产品定义。 只改
   * status，不删除成员、部门关系或展示资料，保证历史消息的发送者信息可保留。
   */
  public MemberStatusView changeStatus(long tenantId, long memberId, String targetStatus) {
    String target = normalizeStatus(targetStatus);
    TenantMember member = tenantMemberMapper.selectByTenantAndId(tenantId, memberId);
    if (member == null) {
      throw new BusinessException(CoreErrorCode.MEMBER_NOT_FOUND);
    }
    String current = member.getStatus();
    if (target.equals(current)) {
      return new MemberStatusView(memberId, member.getUserId(), current, current);
    }
    if (!isTransitionAllowed(current, target)) {
      throw new BusinessException(CoreErrorCode.MEMBER_STATUS_CONFLICT);
    }
    if (tenantMemberMapper.updateStatusIfCurrent(tenantId, memberId, current, target) == 0) {
      TenantMember latest = tenantMemberMapper.selectByTenantAndId(tenantId, memberId);
      if (latest == null) {
        throw new BusinessException(CoreErrorCode.MEMBER_NOT_FOUND);
      }
      if (!target.equals(latest.getStatus())) {
        throw new BusinessException(CoreErrorCode.MEMBER_STATUS_CONFLICT);
      }
      return new MemberStatusView(memberId, latest.getUserId(), current, target);
    }
    return new MemberStatusView(memberId, member.getUserId(), current, target);
  }

  /** 归一化成员状态：去空白并大写，非枚举值按参数错误拒绝。 */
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

  /** 成员状态迁移是否合法：LEFT 为终态，其余只允许指定的相邻迁移。 */
  private static boolean isTransitionAllowed(String current, String target) {
    return switch (current) {
      case "ACTIVE" -> "DISABLED".equals(target) || "LEFT".equals(target);
      case "DISABLED" -> "ACTIVE".equals(target) || "LEFT".equals(target);
      default -> false;
    };
  }

  /** 登录时列出账号可进入的租户。已被禁用/离职的成员与停用租户不返回。 */
  public List<MembershipView> listActiveMemberships(long userId) {
    List<MembershipRow> rows = tenantMemberMapper.selectActiveMemberships(userId);
    if (rows.isEmpty()) {
      return List.of();
    }
    Map<Long, List<String>> rolesByMember =
        tenantMemberRoleMapper.selectRolesByUserId(userId).stream()
            .collect(
                Collectors.groupingBy(
                    MemberRoleRow::getMemberId,
                    Collectors.mapping(MemberRoleRow::getRoleCode, Collectors.toList())));
    return rows.stream()
        .map(
            row ->
                new MembershipView(
                    row.getTenantId(),
                    row.getTenantCode(),
                    row.getTenantName(),
                    row.getMemberId(),
                    row.getDisplayName(),
                    row.getStatus(),
                    rolesByMember.getOrDefault(row.getMemberId(), List.of())))
        .toList();
  }
}
