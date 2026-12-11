package com.nightim.core.member.mapper.row;

public class MemberRoleRow {

  private Long memberId;
  private String roleCode;

  /** 获取成员 ID。 */
  public Long getMemberId() {
    return memberId;
  }

  /** 设置成员 ID。 */
  public void setMemberId(Long memberId) {
    this.memberId = memberId;
  }

  /** 获取角色编码。 */
  public String getRoleCode() {
    return roleCode;
  }

  /** 设置角色编码。 */
  public void setRoleCode(String roleCode) {
    this.roleCode = roleCode;
  }
}
