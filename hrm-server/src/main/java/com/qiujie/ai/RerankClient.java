package com.qiujie.ai;

import java.util.List;

/**
 * 重排模型端口：给「查询 + 候选文档」逐条打分。
 * <p>
 * 只负责打分，不负责排序、去重或截断——那些是检索策略，留在调用方。
 * 重排不是 OpenAI 官方接口，各家以「OpenAI 风格」自行约定 {@code /v1/rerank}，
 * 协议差异由实现类吸收。
 * </p>
 */
public interface RerankClient {

    /**
     * 对候选文档逐条打分，返回与入参等长的分数表（位置一一对应）。
     *
     * @param query     检索问题
     * @param documents 候选文本（顺序即返回顺序）
     * @return 分数表；未启用、候选为空或请求失败时返回 null，由调用方退回原顺序
     */
    List<Double> scores(String query, List<String> documents);
}