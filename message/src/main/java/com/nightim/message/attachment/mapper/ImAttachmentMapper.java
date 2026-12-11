package com.nightim.message.attachment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.nightim.message.attachment.entity.ImAttachment;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ImAttachmentMapper extends BaseMapper<ImAttachment> {

  /** 按租户 + 附件 ID 查询附件元数据。 */
  @Select(
      """
            SELECT id, tenant_id, file_id, uploader_member_id, storage_key, file_name, file_size,
                   content_type, checksum, status, conversation_id, message_id, created_at, bound_at
            FROM im_attachment
            WHERE tenant_id = #{tenantId}
              AND file_id = #{fileId}
            """)
  ImAttachment selectByFileId(@Param("tenantId") long tenantId, @Param("fileId") String fileId);

  /** 事务内条件绑定：只有上传者本人且仍为 PENDING 的附件能绑定一次。 返回 0 表示已被其他消息占用或附件不存在，调用方必须回滚整个消息事务。 */
  @Update(
      """
            UPDATE im_attachment
            SET status = 'BOUND',
                conversation_id = #{conversationId},
                message_id = #{messageId},
                bound_at = CURRENT_TIMESTAMP(3)
            WHERE tenant_id = #{tenantId}
              AND file_id = #{fileId}
              AND uploader_member_id = #{uploaderMemberId}
              AND status = 'PENDING'
            """)
  int bind(
      @Param("tenantId") long tenantId,
      @Param("fileId") String fileId,
      @Param("uploaderMemberId") long uploaderMemberId,
      @Param("conversationId") long conversationId,
      @Param("messageId") long messageId);
}
