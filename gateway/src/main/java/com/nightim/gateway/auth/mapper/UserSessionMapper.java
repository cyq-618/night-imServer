package com.nightim.gateway.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.nightim.gateway.auth.entity.UserSession;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface UserSessionMapper extends BaseMapper<UserSession> {

  /** 条件撤销：并发刷新同一 token 时只有一个请求能成功。 */
  @Update(
      "UPDATE user_session SET revoked_at = #{revokedAt} WHERE id = #{id} AND revoked_at IS NULL")
  int revokeIfActive(@Param("id") long id, @Param("revokedAt") LocalDateTime revokedAt);

  /** 发现刷新令牌重放时撤销整个轮换家族。 */
  @Update(
      "UPDATE user_session SET revoked_at = #{revokedAt} WHERE family_id = #{familyId} AND revoked_at IS NULL")
  int revokeFamily(@Param("familyId") String familyId, @Param("revokedAt") LocalDateTime revokedAt);

  /** 成员被禁用/离职时，立即撤销该账号在该租户下所有设备的刷新会话。 access token 仍受 30 分钟有效期约束，不做逐请求撤销。 */
  @Update(
      """
            UPDATE user_session
            SET revoked_at = #{revokedAt}
            WHERE user_id = #{userId}
              AND tenant_id = #{tenantId}
              AND revoked_at IS NULL
            """)
  int revokeByUserAndTenant(
      @Param("userId") long userId,
      @Param("tenantId") long tenantId,
      @Param("revokedAt") LocalDateTime revokedAt);
}
