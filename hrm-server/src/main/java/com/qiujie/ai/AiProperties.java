package com.qiujie.ai;

import lombok.Data;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 模型平台连接配置：对话、嵌入、重排三组彼此独立。
 * <p>
 * 三者可能分属不同平台，因此不设共享的默认地址或默认密钥；同一平台时把三组的
 * {@code base-url} 与 {@code api-key} 写成相同值即可。
 * </p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "ai")
public class AiProperties implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(AiProperties.class);

    private Chat chat = new Chat();

    private Embedding embedding = new Embedding();

    private Rerank rerank = new Rerank();

    /** 单个模型平台的连接信息：地址、密钥、模型名、超时。 */
    @Data
    public static class Endpoint {
        private String baseUrl;
        private String apiKey;
        private String model;
        /** 读超时；null 表示使用该能力在 AiConfig 中的缺省值。 */
        private Duration timeout;
        /** 建立连接的超时；null 表示使用该能力在 AiConfig 中的缺省值。 */
        private Duration connectTimeout;
    }

    /** 对话平台：读超时缺省 60 秒（长回答 + 流式）。 */
    @Data
    public static class Chat extends Endpoint {
    }

    /** 嵌入平台：读超时缺省 30 秒（批量向量化）。 */
    @Data
    public static class Embedding extends Endpoint {
    }

    /** 重排平台：读超时缺省 15 秒（单次打分）。 */
    @Data
    public static class Rerank extends Endpoint {
    }

    @Override
    public void afterPropertiesSet() {
        validate("chat", chat);
        validate("embedding", embedding);
        validate("rerank", rerank);
        log.info("AI 模型平台：chat={} model={} | embedding={} model={} | rerank={} model={}",
                chat.getBaseUrl(), chat.getModel(),
                embedding.getBaseUrl(), embedding.getModel(),
                rerank.getBaseUrl(), rerank.getModel());
    }

    private void validate(String name, Endpoint endpoint) {
        // 启动即失败：缺密钥的模型直到第一次调用才报错，排查成本远高于启动不起来
        requireText(name, "base-url", endpoint.getBaseUrl());
        requireText(name, "api-key", endpoint.getApiKey());
        requireText(name, "model", endpoint.getModel());
    }

    private void requireText(String name, String key, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "缺少配置 ai." + name + "." + key + "：请检查 application.yml 或 .env（变量前缀 AI_）");
        }
    }
}
