package com.nightim.core.department.mapper.row;

public class MemberDepartmentRow {

  private Long memberId;
  private Long departmentId;
  private String departmentName;

  /** 获取成员 ID。 */
  public Long getMemberId() {
    return memberId;
  }

  /** 设置成员 ID。 */
  public void setMemberId(Long memberId) {
    this.memberId = memberId;
  }

  /** 获取部门 ID。 */
  public Long getDepartmentId() {
    return departmentId;
  }

  /** 设置部门 ID。 */
  public void setDepartmentId(Long departmentId) {
    this.departmentId = departmentId;
  }

  /** 获取部门名称。 */
  public String getDepartmentName() {
    return departmentName;
  }

  /** 设置部门名称。 */
  public void setDepartmentName(String departmentName) {
    this.departmentName = departmentName;
  }
}
