package com.nightim.message.read.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ImMessageReadReceiptMapper {

  /**
   * 首次上报时插入一条消息级回执，成员以字符串写入 JSON 数组。 INSERT IGNORE 保证同一消息已有回执时不覆盖。
   *
   * @return 1 表示新建回执行；0 表示该消息已有回执
   */
  @Insert(
      """
            INSERT IGNORE INTO im_message_read_receipt (tenant_id, message_id, read_members)
            VALUES (#{tenantId}, #{messageId}, JSON_ARRAY(CAST(#{memberId} AS CHAR)))
            """)
  int insertIgnoreMember(
      @Param("tenantId") long tenantId,
      @Param("messageId") long messageId,
      @Param("memberId") long memberId);

  /**
   * 已存在回执行时追加成员；JSON_CONTAINS 保证重复上报不产生重复元素。
   *
   * @return 1 表示本次实际追加；0 表示成员已存在或行不存在
   */
  @Update(
      """
            UPDATE im_message_read_receipt
            SET read_members = JSON_ARRAY_APPEND(read_members, '$', CAST(#{memberId} AS CHAR))
            WHERE tenant_id = #{tenantId}
              AND message_id = #{messageId}
              AND NOT JSON_CONTAINS(read_members, JSON_QUOTE(CAST(#{memberId} AS CHAR)))
            """)
  int appendMemberIfAbsent(
      @Param("tenantId") long tenantId,
      @Param("messageId") long messageId,
      @Param("memberId") long memberId);

  /** 查询消息的已读成员 JSON 数组；没有回执行时返回 null。 */
  @Select(
      """
            SELECT read_members
            FROM im_message_read_receipt
            WHERE tenant_id = #{tenantId}
              AND message_id = #{messageId}
            """)
  String selectReadMembers(@Param("tenantId") long tenantId, @Param("messageId") long messageId);

  /** 消费端攒批落库前确保回执行存在，先写空数组。 */
  @Insert(
      """
            INSERT IGNORE INTO im_message_read_receipt (tenant_id, message_id, read_members)
            VALUES (#{tenantId}, #{messageId}, JSON_ARRAY())
            """)
  int insertIgnoreEmpty(@Param("tenantId") long tenantId, @Param("messageId") long messageId);

  /** 锁定回执行并读取当前已读成员，供攒批合并使用。 */
  @Select(
      """
            SELECT read_members
            FROM im_message_read_receipt
            WHERE tenant_id = #{tenantId}
              AND message_id = #{messageId}
            FOR UPDATE
            """)
  String selectReadMembersForUpdate(
      @Param("tenantId") long tenantId, @Param("messageId") long messageId);

  /** 用合并后的 JSON 数组覆盖已读成员。 */
  @Update(
      """
            UPDATE im_message_read_receipt
            SET read_members = #{readMembers}
            WHERE tenant_id = #{tenantId}
              AND message_id = #{messageId}
            """)
  int updateReadMembers(
      @Param("tenantId") long tenantId,
      @Param("messageId") long messageId,
      @Param("readMembers") String readMembers);
}
