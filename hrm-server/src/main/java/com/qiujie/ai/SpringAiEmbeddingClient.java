package com.qiujie.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;

import java.util.ArrayList;
import java.util.List;

/**
 * {@link EmbeddingClient} 的 Spring AI 实现。
 * <p>
 * 底层 {@link OpenAiEmbeddingModel} 由 {@link AiConfig} 按 {@code ai.embedding.*} 手动构造，
 * 可以指向与对话、重排完全不同的平台。
 * </p>
 */
public class SpringAiEmbeddingClient implements EmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(SpringAiEmbeddingClient.class);

    /** 单次请求的文本条数：平台对批量大小有上限，分批后单批失败只影响该批。 */
    static final int BATCH_SIZE = 10;

    private final EmbeddingModel embeddingModel;

    public SpringAiEmbeddingClient(EmbeddingModel embeddingModel) {
        this.embeddingModel = embeddingModel;
    }

    @Override
    public float[] embed(String text) {
        return embeddingModel.embed(text);
    }

    @Override
    public List<float[]> embedAll(List<String> texts) {
        List<float[]> all = new ArrayList<>(texts.size());
        for (int start = 0; start < texts.size(); start += BATCH_SIZE) {
            int end = Math.min(start + BATCH_SIZE, texts.size());
            all.addAll(embeddingModel.embed(texts.subList(start, end)));
        }
        return all;
    }

    /**
     * 取一组文本向量化后的维度。
     * <p>只用于启动时的维度校验，代价是一次极短文本的嵌入请求。</p>
     */
    int probeDimension() {
        if (embeddingModel instanceof OpenAiEmbeddingModel) {
            // 优先用模型函数自报的维度，省一次网络请求
            return embeddingModel.dimensions();
        }
        return embed("ping").length;
    }

    /** 供启动校验使用：维度不一致时抛出异常，避免把维度不同的向量写进同一列。 */
    void checkDimension(int tableDimension) {
        int modelDimension;
        try {
            modelDimension = probeDimension();
        } catch (Exception e) {
            log.warn("Embedding 维度探测失败（不影响启动）：{}", e.getMessage());
            return;
        }
        if (modelDimension != tableDimension) {
            throw new IllegalStateException(String.format(
                    "嵌入模型维度不一致：kb_chunk.embedding 列=%d，当前模型=%d。"
                            + "需重建 kb_chunk.embedding 列并重新摄入全部文档后再启动",
                    tableDimension, modelDimension));
        }
        log.info("Embedding 维度校验通过：{} 维", modelDimension);
    }
}