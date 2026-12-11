package com.nightim.gateway.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nightim.common.error.BusinessException;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.CoreIdentityClient;
import com.nightim.gateway.auth.mapper.UserSessionMapper;
import com.nightim.gateway.member.dto.MemberStatusView;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;

class MemberAdminServiceTest {

  private final CoreIdentityClient coreIdentityClient = mock(CoreIdentityClient.class);
  private final UserSessionMapper sessionMapper = mock(UserSessionMapper.class);
  private final Clock clock =
      Clock.fixed(Instant.parse("2026-11-30T00:00:00Z"), ZoneId.of("Asia/Shanghai"));
  private final MemberAdminService service =
      new MemberAdminService(coreIdentityClient, sessionMapper, clock);

  private static final AuthContext ADMIN =
      new AuthContext(1L, 10L, 99L, "device-1", List.of("ADMIN"));

  @Test
  void adminDisablesMemberAndRevokesSessions() {
    when(coreIdentityClient.changeMemberStatus(10L, 5L, "DISABLED"))
        .thenReturn(new CoreIdentityClient.MemberStatusDto(5L, 77L, "ACTIVE", "DISABLED"));
    when(sessionMapper.revokeByUserAndTenant(eq(77L), eq(10L), any())).thenReturn(2);

    MemberStatusView view = service.changeStatus(ADMIN, 5L, " disabled ");

    assertThat(view.memberId()).isEqualTo(5L);
    assertThat(view.status()).isEqualTo("DISABLED");
    verify(sessionMapper).revokeByUserAndTenant(eq(77L), eq(10L), any());
  }

  @Test
  void enablingMemberDoesNotRevokeNewSessions() {
    when(coreIdentityClient.changeMemberStatus(10L, 5L, "ACTIVE"))
        .thenReturn(new CoreIdentityClient.MemberStatusDto(5L, 77L, "DISABLED", "ACTIVE"));

    MemberStatusView view = service.changeStatus(ADMIN, 5L, "ACTIVE");

    assertThat(view.status()).isEqualTo("ACTIVE");
    verify(sessionMapper, never()).revokeByUserAndTenant(anyLong(), anyLong(), any());
  }

  @Test
  void rejectsNonAdminOperator() {
    AuthContext member = new AuthContext(1L, 10L, 99L, "device-1", List.of("MEMBER"));

    assertThatThrownBy(() -> service.changeStatus(member, 5L, "DISABLED"))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40301));
    verifyNoInteractions(coreIdentityClient, sessionMapper);
  }

  @Test
  void rejectsDisablingSelf() {
    assertThatThrownBy(() -> service.changeStatus(ADMIN, 99L, "DISABLED"))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40301));
    verifyNoInteractions(coreIdentityClient, sessionMapper);
  }

  @Test
  void rejectsUnknownTargetStatus() {
    assertThatThrownBy(() -> service.changeStatus(ADMIN, 5L, "PENDING"))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40001));
    verifyNoInteractions(coreIdentityClient, sessionMapper);
  }
}
