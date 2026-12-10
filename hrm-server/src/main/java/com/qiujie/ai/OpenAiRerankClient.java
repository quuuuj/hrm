package com.qiujie.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于 OpenAI 风格 {@code /v1/rerank} 的重排客户端。
 * <p>
 * 请求体 {@code {model, query, documents}}，响应中 {@code results} 为
 * {@code [{index, relevance_score}]}；顶层缺失时兼容包一层 {@code output.results} 的平台。
 * 重排接口不是 OpenAI 官方标准，各平台字段以「OpenAI 风格」自行约定，协议差异集中在本类。
 * </p>
 * <p>
 * 失败语义：任何异常都返回 null，由调用方保留原顺序——重排只做精排，
 * 不可用不应让检索链路中断。
 * </p>
 */
public class OpenAiRerankClient implements RerankClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiRerankClient.class);

    private final RestTemplate restTemplate;
    private final ObjectMapper mapper;
    private final String model;
    private final String apiKey;
    private final String rerankUrl;
    private final boolean enabled;
    private final int maxCharsPerDoc;

    /**
     * @param restTemplate   由 {@link AiConfig} 创建，已按 {@code ai.rerank.*} 设好超时
     * @param mapper         JSON 解析器
     * @param baseUrl        平台地址；去尾斜杠后拼 {@code /rerank}
     * @param apiKey         Bearer 令牌
     * @param model          重排模型名
     * @param enabled        是否启用；关闭时直接返回 null
     * @param maxCharsPerDoc 单条候选送重排前的截断字数；0 表示不截断
     */
    public OpenAiRerankClient(RestTemplate restTemplate, ObjectMapper mapper,
                              String baseUrl, String apiKey, String model,
                              boolean enabled, int maxCharsPerDoc) {
        this.restTemplate = restTemplate;
        this.mapper = mapper;
        this.apiKey = apiKey;
        this.model = model;
        this.enabled = enabled;
        this.maxCharsPerDoc = maxCharsPerDoc;
        this.rerankUrl = buildRerankUrl(baseUrl);
    }

    /**
     * 按 OpenAI 风格推导重排地址：baseUrl 去尾斜杠后拼接 {@code /rerank}。
     * <p>调用方传入的地址若已带 {@code /v1}，结果即 {@code .../v1/rerank}。</p>
     */
    static String buildRerankUrl(String baseUrl) {
        String base = baseUrl == null ? "" : baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/rerank";
    }

    @Override
    public List<Double> scores(String query, List<String> documents) {
        if (!enabled || documents == null || documents.isEmpty() || query == null || query.isBlank()) {
            return null;
        }
        List<String> texts = documents.stream().map(this::truncateForRerank).toList();
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.setBearerAuth(apiKey);

            log.info("Rerank request: url={}, candidates={}", rerankUrl, texts.size());
            String response = restTemplate.postForObject(rerankUrl,
                    new HttpEntity<>(buildBody(query, texts), headers), String.class);
            return parseScores(response, texts.size());
        } catch (Exception e) {
            log.warn("Rerank failed, fallback to original order: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 单条候选截断到重排模型可接受的输入长度。
     * <p>
     * 切片上限 1000 字，但部分免费档对单条文档的输入长度有限制（实测超过约 640 字会被拒绝），
     * 截断后仍保留开头语义；重排只用于排序，不影响最终答案取材。
     * </p>
     */
    String truncateForRerank(String text) {
        if (text == null || maxCharsPerDoc <= 0 || text.length() <= maxCharsPerDoc) {
            return text;
        }
        return text.substring(0, maxCharsPerDoc);
    }

    /** 请求体：OpenAI 风格把 model / query / documents 放顶层。 */
    Map<String, Object> buildBody(String query, List<String> texts) {
        Map<String, Object> body = new HashMap<>();
        body.put("model", model);
        body.put("query", query);
        body.put("documents", texts);
        return body;
    }

    /**
     * 解析响应，返回与候选切片等长的分数表。
     * <p>
     * 响应形如 {@code {"results":[{"index":0,"relevance_score":0.89}]}}；
     * 部分平台仍包一层 {@code output.results}，两者都认。
     * 缺失的 index 记 0 分（保持位置对齐，避免错位打分）。
     * </p>
     */
    List<Double> parseScores(String response, int expectedSize) {
        if (response == null || response.isBlank()) {
            return null;
        }
        try {
            JsonNode root = mapper.readTree(response);
            JsonNode results = root.path("results");
            if (!results.isArray() || results.isEmpty()) {
                results = root.path("output").path("results");
            }
            if (!results.isArray() || results.isEmpty()) {
                return null;
            }
            List<Double> scores = new ArrayList<>(expectedSize);
            for (int i = 0; i < expectedSize; i++) {
                scores.add(0.0);
            }
            for (JsonNode item : results) {
                int index = item.path("index").asInt(-1);
                if (index < 0 || index >= expectedSize) {
                    continue;
                }
                scores.set(index, item.path("relevance_score").asDouble(0));
            }
            return scores;
        } catch (Exception e) {
            log.warn("Rerank response parse failed: {}", e.getMessage());
            return null;
        }
    }
}
