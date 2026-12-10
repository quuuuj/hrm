package com.qiujie.chat.dto;

import com.qiujie.chat.service.SearchResult;

/**
 * 单条问答引用（随 SSE {@code meta} 事件下发给前端展示）。
 * <p>
 * 只携带展示所需的最小字段：来源文档名、切片 ID、相关度、命中的检索通道与切片摘要。
 * 切片全文仍可通过 {@code chunkId} 回查 {@code kb_chunk}，不在事件里重复传输。
 * </p>
 */
public record ChatCitationVO(String documentName, Long chunkId, double relevance,
                             String retrievalSource, String snippet) {

    /** 摘要长度上限；超出部分截断并补省略号。 */
    private static final int SNIPPET_MAX_CHARS = 200;

    public static ChatCitationVO of(SearchResult sr) {
        SearchResult.ChannelScores channels = sr.channels();
        return new ChatCitationVO(
                sr.documentName(),
                sr.chunkId(),
                sr.relevance(),
                channels == null ? null : channels.retrievalSource(),
                snippet(sr.chunkText()));
    }

    /** 折成单行并截断，避免多行切片把气泡撑开。 */
    private static String snippet(String text) {
        if (text == null) {
            return null;
        }
        String flat = text.replaceAll("\\s+", " ").trim();
        return flat.length() <= SNIPPET_MAX_CHARS
                ? flat
                : flat.substring(0, SNIPPET_MAX_CHARS) + "…";
    }
}