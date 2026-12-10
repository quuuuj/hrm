package com.qiujie.chat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.qiujie.chat.entity.ChatQaCitation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 知识库问答引用明细 Mapper
 */
@Mapper
public interface ChatQaCitationMapper extends BaseMapper<ChatQaCitation> {

    /**
     * 该切片是否被当前用户的某次问答引用过。
     * <p>用于「查看引用原文」的越权校验：只有提问者自己拿到过的引用才允许展开，
     * 否则任何登录用户都可以按 chunkId 枚举知识库全文，绕过 kb:document:list 权限。</p>
     */
    @Select("SELECT COUNT(1) FROM chat_qa_citation c "
            + "INNER JOIN chat_qa_record r ON c.qa_record_id = r.id "
            + "WHERE c.chunk_id = #{chunkId} AND r.staff_id = #{staffId}")
    int countCitedByStaff(@Param("chunkId") Long chunkId, @Param("staffId") Integer staffId);
}
