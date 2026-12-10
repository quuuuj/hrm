package com.qiujie.chat.dto;

/**
 * 引用切片详情（供「参考来源」弹窗展示原文）。
 * <p>由 {@code chunkId} 回查 PG 的 {@code kb_chunk} 得到；切片被清理时查不到，接口返回业务错误。</p>
 */
public record ChatChunkVO(Long chunkId, String documentName, Integer chunkIndex, String chunkText) {
}