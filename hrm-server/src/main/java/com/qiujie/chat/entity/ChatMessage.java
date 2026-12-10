package com.qiujie.chat.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 统一问答消息实体 (MySQL)。
 */
@Data
@Accessors(chain = true)
@TableName("chat_message")
public class ChatMessage implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("session_id")
    private Long sessionId;

    /** USER / ASSISTANT */
    @TableField("role")
    private String role;

    @TableField("content")
    private String content;

    /**
     * 结构化载荷（JSON 字符串）：助手消息在此保存引用来源等展示数据。
     * <p>没有附带数据的消息保持 null，不写空数组。</p>
     */
    @TableField("structured_payload")
    private String structuredPayload;

    @TableField("create_time")
    private LocalDateTime createTime;
}
