package com.qiujie.ai;

import java.util.List;

/**
 * 嵌入模型端口：把文本变成向量。
 * <p>
 * 嵌入模型只负责「文本 → 固定维度浮点数组」，不生成文字。向量维度与知识库表
 * {@code kb_chunk.embedding} 的列定义绑定，换模型时维度必须一致，否则需重建列并重新摄入。
 * </p>
 */
public interface EmbeddingClient {

    /**
     * 单条文本向量化。
     *
     * @param text 待向量化文本
     * @return 向量
     */
    float[] embed(String text);

    /**
     * 批量向量化；分批大小与重试由实现负责，返回顺序与入参一致。
     *
     * @param texts 待向量化文本
     * @return 与入参等长的向量列表
     */
    List<float[]> embedAll(List<String> texts);
}