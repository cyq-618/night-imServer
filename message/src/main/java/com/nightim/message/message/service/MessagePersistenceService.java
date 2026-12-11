package com.nightim.message.message.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.message.attachment.dto.AttachmentDescriptor;
import com.nightim.message.attachment.mapper.ImAttachmentMapper;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.error.MessageErrorCode;
import com.nightim.message.message.dto.MessagePayload;
import com.nightim.message.message.dto.PersistedMessage;
import com.nightim.message.message.dto.SendMessageCommand;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.read.service.ConversationReadCursorService;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 消息权威写入事务：锁会话序号行 -> 分配 seq -> 插入正文 -> 绑定附件 -> 更新 last_seq，全部同事务提交。
 * 事务内只做数据库操作，不发起任何网络调用；附件内容是否真实上传由对象存储在校验下载时兜底。
 */
@Service
public class MessagePersistenceService {

  private final ImMessageMapper messageMapper;
  private final MessageConversationMapper conversationMapper;
  private final ImAttachmentMapper attachmentMapper;
  private final ConversationReadCursorService readCursorService;
  private final ObjectMapper objectMapper;

  /** 创建消息持久化服务。 */
  public MessagePersistenceService(
      ImMessageMapper messageMapper,
      MessageConversationMapper conversationMapper,
      ImAttachmentMapper attachmentMapper,
      ConversationReadCursorService readCursorService,
      ObjectMapper objectMapper) {
    this.messageMapper = messageMapper;
    this.conversationMapper = conversationMapper;
    this.attachmentMapper = attachmentMapper;
    this.readCursorService = readCursorService;
    this.objectMapper = objectMapper;
  }

  /** 单事务写权威正文：锁会话行分配 seq、校验成员、插入正文并条件绑定附件，任一步失败整体回滚。 返回正文与事务内读到的会话类型，供提交后展开扇出时直接使用。 */
  @Transactional
  public PersistedMessage persist(SendMessageCommand command, AttachmentDescriptor attachment) {
    // 获取当前会话
    ConversationRow conversation =
        conversationMapper.selectActiveForUpdate(command.tenantId(), command.conversationId());

    // 如果会话为空，抛出异常
    if (conversation == null) {
      throw new BusinessException(MessageErrorCode.CONVERSATION_NOT_FOUND);
    }

    // 权限校验
    if (conversationMapper.countMember(
            command.tenantId(), command.conversationId(), command.senderMemberId())
        == 0) {
      throw new BusinessException(MessageErrorCode.NOT_CONVERSATION_MEMBER);
    }

    long seq = (conversation.getLastSeq() == null ? 0L : conversation.getLastSeq()) + 1;

    // 更新会话
    if (conversationMapper.updateLastSeq(command.tenantId(), command.conversationId(), seq) != 1) {
      throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
    }

    // 构建消息体
    ImMessage message = new ImMessage();
    message.setMessageUuid(UUID.randomUUID().toString());
    message.setTenantId(command.tenantId());
    message.setConversationId(command.conversationId());
    message.setSeq(seq);
    message.setSenderMemberId(command.senderMemberId());
    message.setClientMsgId(command.clientMsgId());
    message.setMsgType(command.type().name());
    // 事务内不做对象存储 HEAD；未真实上传时下载 URL 会由存储返回 404。
    message.setPayloadJson(payloadJson(command.text(), attachment));
    // 入库
    messageMapper.insert(message);

    if (attachment != null
        && attachmentMapper.bind(
                command.tenantId(),
                attachment.fileId(),
                command.senderMemberId(),
                command.conversationId(),
                message.getId())
            != 1) {
      // 并发发送或重复使用附件：抛异常回滚消息与 seq，file_id 不能被两条消息共用。
      throw new BusinessException(MessageErrorCode.ATTACHMENT_ALREADY_BOUND);
    }
    // 发送者本人显然已读自己的消息；推进水位，避免其其他设备因自己的消息产生红点。
    readCursorService.advance(
        command.tenantId(), command.conversationId(), command.senderMemberId(), seq);
    return new PersistedMessage(message, conversation.getConversationType());
  }

  /** 序列化正文或附件引用为 payload_json；序列化失败抛内部错误以回滚事务。 */
  private String payloadJson(String text, AttachmentDescriptor attachment) {
    MessagePayload payload =
        attachment == null
            ? new MessagePayload(text, null, null, null, null, null)
            : new MessagePayload(
                null,
                attachment.fileId(),
                attachment.fileName(),
                attachment.fileSize(),
                attachment.contentType(),
                attachment.checksum());
    try {
      return objectMapper.writeValueAsString(payload);
    } catch (JsonProcessingException e) {
      throw new BusinessException(
          CommonErrorCode.INTERNAL_ERROR, CommonErrorCode.INTERNAL_ERROR.message(), e);
    }
  }
}
