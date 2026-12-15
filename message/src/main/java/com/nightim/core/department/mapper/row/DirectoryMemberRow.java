package com.nightim.core.department.mapper.row;

public class DirectoryMemberRow {

  private Long memberId;
  private String displayName;
  private String avatarUrl;
  private String memberNo;

  /** 获取成员 ID。 */
  public Long getMemberId() {
    return memberId;
  }

  /** 设置成员 ID。 */
  public void setMemberId(Long memberId) {
    this.memberId = memberId;
  }

  /** 获取显示名称。 */
  public String getDisplayName() {
    return displayName;
  }

  /** 设置显示名称。 */
  public void setDisplayName(String displayName) {
    this.displayName = displayName;
  }

  /** 获取头像地址。 */
  public String getAvatarUrl() {
    return avatarUrl;
  }

  /** 设置头像地址。 */
  public void setAvatarUrl(String avatarUrl) {
    this.avatarUrl = avatarUrl;
  }

  /** 获取成员编号。 */
  public String getMemberNo() {
    return memberNo;
  }

  /** 设置成员编号。 */
  public void setMemberNo(String memberNo) {
    this.memberNo = memberNo;
  }
}
