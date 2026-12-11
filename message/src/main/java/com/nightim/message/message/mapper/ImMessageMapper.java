package com.nightim.message.message.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.nightim.message.message.entity.ImMessage;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ImMessageMapper extends BaseMapper<ImMessage> {

  /** 幂等前置查询只作快速命中，并发正确性由 UNIQUE(client_msg_id) 仲裁。 */
  @Select(
      """
            SELECT id, message_uuid, tenant_id, conversation_id, seq, sender_member_id,
                   client_msg_id, msg_type, payload_json, created_at
            FROM im_message
            WHERE client_msg_id = #{clientMsgId}
            """)
  ImMessage selectByClientMsgId(@Param("clientMsgId") String clientMsgId);

  /** 已读回执与撤回按客户端上报的 message_uuid 定位权威消息；必须带 tenant_id 防止跨租户。 */
  @Select(
      """
            SELECT id, message_uuid, tenant_id, conversation_id, seq, sender_member_id,
                   recalled_at, recalled_by_member_id, created_at
            FROM im_message
            WHERE tenant_id = #{tenantId}
              AND message_uuid = #{messageUuid}
            """)
  ImMessage selectByMessageUuid(
      @Param("tenantId") long tenantId, @Param("messageUuid") String messageUuid);

  /** 已读回执批量校验：一次查出本批上报里属于本租户的消息，避免逐条回表。 */
  @Select(
      """
            <script>
            SELECT id, message_uuid, tenant_id, conversation_id, sender_member_id
            FROM im_message
            WHERE tenant_id = #{tenantId}
              AND message_uuid IN
              <foreach collection="messageUuids" item="uuid" open="(" separator="," close=")">
                  #{uuid}
              </foreach>
            </script>
            """)
  List<ImMessage> selectByMessageUuids(
      @Param("tenantId") long tenantId, @Param("messageUuids") List<String> messageUuids);

  /** 增量同步按会话权威正文顺序扫描。服务端不按发送者过滤，成员自己发送的消息 同样必须同步到其其他设备；调用方用 limit + 1 判断是否还有下一页。 */
  @Select(
      """
            SELECT id, message_uuid, tenant_id, conversation_id, seq, sender_member_id,
                   client_msg_id, msg_type, payload_json, recalled_at, recalled_by_member_id, created_at
            FROM im_message
            WHERE tenant_id = #{tenantId}
              AND conversation_id = #{conversationId}
              AND seq > #{afterSeq}
            ORDER BY seq
            LIMIT #{limit}
            """)
  List<ImMessage> selectAfterSeq(
      @Param("tenantId") long tenantId,
      @Param("conversationId") long conversationId,
      @Param("afterSeq") long afterSeq,
      @Param("limit") int limit);

  /** 条件撤回：只有未撤回且在时间窗口内的消息才会更新。 0 行表示并发撤回或已超出窗口，由调用方重新读取后判定，避免重复发布事件。 */
  @Update(
      """
            UPDATE im_message
            SET recalled_at = #{recalledAt},
                recalled_by_member_id = #{operatorMemberId}
            WHERE tenant_id = #{tenantId}
              AND id = #{messageId}
              AND recalled_at IS NULL
              AND created_at >= #{notBefore}
            """)
  int markRecalled(
      @Param("tenantId") long tenantId,
      @Param("messageId") long messageId,
      @Param("operatorMemberId") long operatorMemberId,
      @Param("recalledAt") LocalDateTime recalledAt,
      @Param("notBefore") LocalDateTime notBefore);

  /**
   * 撤回同步补偿：按撤回时间升序扫描。同毫秒撤回可能被分页截断， 调用方返回的 scannedThroughRecalledAt 会回退 1ms 让下一轮重新取回边界记录， 客户端按
   * messageId 幂等应用。
   */
  @Select(
      """
            SELECT id, message_uuid, tenant_id, conversation_id, seq, sender_member_id,
                   recalled_at, recalled_by_member_id
            FROM im_message
            WHERE tenant_id = #{tenantId}
              AND conversation_id = #{conversationId}
              AND recalled_at IS NOT NULL
              AND recalled_at > #{afterRecalledAt}
            ORDER BY recalled_at, id
            LIMIT #{limit}
            """)
  List<ImMessage> selectRecallsAfter(
      @Param("tenantId") long tenantId,
      @Param("conversationId") long conversationId,
      @Param("afterRecalledAt") LocalDateTime afterRecalledAt,
      @Param("limit") int limit);
}
