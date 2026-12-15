package com.nightim.core.member.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nightim.common.error.BusinessException;
import com.nightim.core.member.dto.MemberStatusView;
import com.nightim.core.member.dto.MembershipView;
import com.nightim.core.member.entity.TenantMember;
import com.nightim.core.member.mapper.TenantMemberMapper;
import com.nightim.core.member.mapper.TenantMemberRoleMapper;
import com.nightim.core.member.mapper.row.MemberRoleRow;
import com.nightim.core.member.mapper.row.MembershipRow;
import java.util.List;
import org.junit.jupiter.api.Test;

class TenantMemberServiceTest {

  private final TenantMemberMapper memberMapper = mock(TenantMemberMapper.class);
  private final TenantMemberRoleMapper roleMapper = mock(TenantMemberRoleMapper.class);
  private final TenantMemberService service = new TenantMemberService(memberMapper, roleMapper);

  @Test
  void returnsMembershipsWithRoles() {
    MembershipRow row = new MembershipRow();
    row.setMemberId(11L);
    row.setTenantId(1L);
    row.setTenantCode("acme");
    row.setTenantName("Acme");
    row.setDisplayName("Alice");
    row.setStatus("ACTIVE");
    when(memberMapper.selectActiveMemberships(7L)).thenReturn(List.of(row));

    MemberRoleRow role = new MemberRoleRow();
    role.setMemberId(11L);
    role.setRoleCode("ADMIN");
    when(roleMapper.selectRolesByUserId(7L)).thenReturn(List.of(role));

    List<MembershipView> views = service.listActiveMemberships(7L);

    assertThat(views).hasSize(1);
    assertThat(views.get(0).tenantId()).isEqualTo(1L);
    assertThat(views.get(0).tenantName()).isEqualTo("Acme");
    assertThat(views.get(0).displayName()).isEqualTo("Alice");
    assertThat(views.get(0).roles()).containsExactly("ADMIN");
  }

  @Test
  void skipsRoleQueryWhenNoMembership() {
    when(memberMapper.selectActiveMemberships(8L)).thenReturn(List.of());

    assertThat(service.listActiveMemberships(8L)).isEmpty();
    verifyNoInteractions(roleMapper);
  }

  @Test
  void disablesActiveMemberWithoutDeletingProfile() {
    when(memberMapper.selectByTenantAndId(1L, 11L)).thenReturn(member(11L, 7L, "ACTIVE"));
    when(memberMapper.updateStatusIfCurrent(1L, 11L, "ACTIVE", "DISABLED")).thenReturn(1);

    MemberStatusView view = service.changeStatus(1L, 11L, " disabled ");

    assertThat(view.memberId()).isEqualTo(11L);
    assertThat(view.userId()).isEqualTo(7L);
    assertThat(view.previousStatus()).isEqualTo("ACTIVE");
    assertThat(view.status()).isEqualTo("DISABLED");
    verify(memberMapper).updateStatusIfCurrent(1L, 11L, "ACTIVE", "DISABLED");
  }

  @Test
  void sameStatusIsIdempotent() {
    when(memberMapper.selectByTenantAndId(1L, 11L)).thenReturn(member(11L, 7L, "DISABLED"));

    MemberStatusView view = service.changeStatus(1L, 11L, "DISABLED");

    assertThat(view.status()).isEqualTo("DISABLED");
    assertThat(view.previousStatus()).isEqualTo("DISABLED");
    verify(memberMapper, never())
        .updateStatusIfCurrent(anyLong(), anyLong(), anyString(), anyString());
  }

  @Test
  void leftIsTerminal() {
    when(memberMapper.selectByTenantAndId(1L, 11L)).thenReturn(member(11L, 7L, "LEFT"));

    assertThatThrownBy(() -> service.changeStatus(1L, 11L, "ACTIVE"))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40902));
    verify(memberMapper, never())
        .updateStatusIfCurrent(anyLong(), anyLong(), anyString(), anyString());
  }

  @Test
  void rejectsUnknownMember() {
    when(memberMapper.selectByTenantAndId(1L, 99L)).thenReturn(null);

    assertThatThrownBy(() -> service.changeStatus(1L, 99L, "DISABLED"))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40404));
  }

  @Test
  void rejectsUnknownStatusBeforeLoadingMember() {
    assertThatThrownBy(() -> service.changeStatus(1L, 11L, "PENDING"))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40001));
    verifyNoInteractions(memberMapper);
  }

  @Test
  void concurrentChangeToSameTargetIsTreatedAsSuccess() {
    when(memberMapper.selectByTenantAndId(1L, 11L))
        .thenReturn(member(11L, 7L, "ACTIVE"), member(11L, 7L, "DISABLED"));
    when(memberMapper.updateStatusIfCurrent(1L, 11L, "ACTIVE", "DISABLED")).thenReturn(0);

    MemberStatusView view = service.changeStatus(1L, 11L, "DISABLED");

    assertThat(view.status()).isEqualTo("DISABLED");
  }

  private static TenantMember member(long id, long userId, String status) {
    TenantMember member = new TenantMember();
    member.setId(id);
    member.setTenantId(1L);
    member.setUserId(userId);
    member.setDisplayName("Alice@Acme");
    member.setStatus(status);
    return member;
  }
}
