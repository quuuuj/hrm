package com.qiujie.document.util;

import java.util.ArrayList;
import java.util.List;

/**
 * 文本切片工具。按段落自然边界分割，兼顾 maxSize 和 overlap。
 * <p>
 * 纯函数：切片参数由调用方传入（{@code kb.chunk.*} 的读取留在消费方），
 * 无 Spring 依赖，可直接零 mock 单测。
 * <p>
 * 三种边界都要守住，缺一不可：
 * <ol>
 *   <li>{@code maxSize}：切片字符上限，保证检索粒度；</li>
 *   <li>段落边界：优先在空行处断开，避免把不相干的两段拼进同一向量；</li>
 *   <li>单段超长硬切：单段自身超过 maxSize 或 token 预算时，按句末标点切成若干片。</li>
 * </ol>
 */
public final class ChunkUtil {

    /** token 估算系数：中文约 1.5 字符/token，英文约 4 字符/token，取偏保守的 2 字符/token。 */
    private static final double CHARS_PER_TOKEN = 2.0;

    /**
     * @param text              清洗后的全文
     * @param maxSize           普通切片的最大字符数（聚合同一片段时生效）
     * @param overlap           相邻切片重叠字符数
     * @param tokenCharBudget   单段硬切的字符预算；调用方按「每 token 最少几个字符」把嵌入模型的
     *                          token 上限折算成字符，防止长英文段落 token 超限
     */
    public static List<ChunkResult> split(String text, int maxSize, int overlap, int tokenCharBudget) {
        List<ChunkResult> chunks = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return chunks;
        }

        // 1. 按段落边界切分
        String[] paragraphs = text.split("\\n\\s*\\n");
        StringBuilder current = new StringBuilder();
        int currentCharStart = 0;
        String overlapText = "";

        for (String para : paragraphs) {
            String trimmed = para.trim();
            if (trimmed.isEmpty()) continue;

            // 单段自身就超过任一上限：先把已累积的收尾，再把超长段硬切成若干片
            if (exceeds(trimmed, maxSize, tokenCharBudget)) {
                if (current.length() > 0) {
                    chunks.add(buildChunk(current.toString(), currentCharStart));
                }
                int paraStart = text.indexOf(trimmed, currentCharStart);
                int start = paraStart < 0 ? currentCharStart : paraStart;
                for (String piece : hardSplit(trimmed, maxSize, tokenCharBudget)) {
                    chunks.add(buildChunk(piece, start));
                    start += piece.length();
                }
                overlapText = "";
                currentCharStart = start;
                current = new StringBuilder();
                continue;
            }

            if (current.length() + trimmed.length() > maxSize && current.length() > 0) {
                chunks.add(buildChunk(current.toString(), currentCharStart));
                // overlap: 保留上一块的结尾部分
                overlapText = current.substring(Math.max(0, current.length() - overlap));
                currentCharStart += current.length() - overlapText.length();
                current = new StringBuilder(overlapText + trimmed + "\n\n");
            } else {
                current.append(trimmed).append("\n\n");
            }
        }

        // 最后一个切片
        if (current.length() > 0) {
            chunks.add(buildChunk(current.toString(), currentCharStart));
        }

        return chunks;
    }

    /** 超长段落的判定口径与片长：maxSize 与 token 折算出的字符预算取小。 */
    private static int hardStep(int maxSize, int tokenCharBudget) {
        return Math.max(1, Math.min(maxSize, tokenCharBudget));
    }

    private static boolean exceeds(String paragraph, int maxSize, int tokenCharBudget) {
        return paragraph.length() > hardStep(maxSize, tokenCharBudget);
    }

    /** 超长段落硬切：每片长度见 {@link #hardStep}，片尾尽量在句末标点断开。 */
    private static List<String> hardSplit(String paragraph, int maxSize, int tokenCharBudget) {
        int step = hardStep(maxSize, tokenCharBudget);
        List<String> pieces = new ArrayList<>();
        int cursor = 0;
        while (cursor < paragraph.length()) {
            int end = Math.min(cursor + step, paragraph.length());
            if (end < paragraph.length()) {
                // 在片尾 1/4 范围内回退到句末标点，避免把一句话拦腰截断
                int floor = cursor + step * 3 / 4;
                for (int i = end - 1; i >= floor; i--) {
                    char c = paragraph.charAt(i);
                    if (c == '。' || c == '！' || c == '？' || c == '；'
                            || c == ';' || c == '.' || c == '!' || c == '?') {
                        end = i + 1;
                        break;
                    }
                }
            }
            String piece = paragraph.substring(cursor, end).trim();
            if (!piece.isEmpty()) {
                pieces.add(piece);
            }
            cursor = end;
        }
        return pieces;
    }

    /** token 估算：按 {@link #CHARS_PER_TOKEN} 折算，向上取整，保证不会低估到超限。 */
    private static int estimateTokens(String text) {
        return (int) Math.ceil(text.length() / CHARS_PER_TOKEN);
    }

    private static ChunkResult buildChunk(String text, int charStart) {
        String trimmed = text.trim();
        int tokenCount = estimateTokens(trimmed);
        return new ChunkResult(trimmed, tokenCount, charStart, charStart + trimmed.length());
    }

    public record ChunkResult(String text, int tokenCount, int charStart, int charEnd) {
    }
}
