package com.qiujie.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.model.SimpleApiKey;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.RetryUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.retry.support.RetryTemplateBuilder;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.reactive.function.client.WebClient;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.List;

/**
 * AI 模型对象的装配中心：对话、嵌入、重排三组配置各自构造，不经过 Spring AI 自动配置。
 * <p>
 * 不用 {@code spring-ai-starter-model-openai} 的原因：它的自动配置只读一套
 * {@code spring.ai.openai.*}，对话与嵌入无法分别指向不同平台。这里改为按
 * {@code ai.chat.*} / {@code ai.embedding.*} / {@code ai.rerank.*} 手动构造，
 * 同时接管原自动配置负责的超时与重试。
 * </p>
 */
@Configuration
public class AiConfig {

    private static final Logger log = LoggerFactory.getLogger(AiConfig.class);

    private static final Duration CHAT_READ_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration EMBEDDING_READ_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration RERANK_READ_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

    /**
     * 请求路径：Spring AI 1.0.0 的默认路径自带 {@code /v1}（{@code /v1/chat/completions}），
     * 会把以 {@code /v1} 结尾的 base-url 拼成 {@code /v1/v1/...}。平台配置约定 base-url 带上
     * {@code /v1}（OpenAI 官方文档的形式），因此这里改成不含前缀的相对路径。
     */
    private static final String COMPLETIONS_PATH = "/chat/completions";
    private static final String EMBEDDINGS_PATH = "/embeddings";

    /** 重试参数：与 application.yml 的 ai-retry.* 一致。 */
    @Value("${ai-retry.max-attempts:2}")
    private int retryMaxAttempts;
    @Value("${ai-retry.initial-interval:500ms}")
    private Duration retryInitialInterval;
    @Value("${ai-retry.multiplier:2}")
    private double retryMultiplier;
    @Value("${ai-retry.max-interval:2s}")
    private Duration retryMaxInterval;

    // ---------- 对话 ----------

    @Bean
    public OpenAiApi chatOpenAiApi(AiProperties properties) {
        return buildApi(properties.getChat(), CHAT_READ_TIMEOUT);
    }

    @Bean
    public SpringAiChatClient springAiChatClient(@Qualifier("chatOpenAiApi") OpenAiApi chatOpenAiApi,
                                                 AiProperties properties) {
        OpenAiChatModel chatModel = OpenAiChatModel.builder()
                .openAiApi(chatOpenAiApi)
                .defaultOptions(OpenAiChatOptions.builder()
                        .model(properties.getChat().getModel())
                        .build())
                .toolCallingManager(DefaultToolCallingManager.builder().build())
                .retryTemplate(chatRetryTemplate())
                .observationRegistry(ObservationRegistry.NOOP)
                .build();
        return new SpringAiChatClient(ChatClient.builder(chatModel).build());
    }

    /**
     * 对话重试：沿用原 {@code spring.ai.retry.*} 参数（最多 2 次、500 毫秒起指数退避、上限 2 秒）。
     * <p>
     * 自动配置移除后若不接管，流式问答在端点抖动时直接失败；而默认重试次数过多会让用户
     * 长时间停在「思考中」，所以次数刻意压低。
     * </p>
     */
    private RetryTemplate chatRetryTemplate() {
        return new RetryTemplateBuilder()
                .maxAttempts(retryMaxAttempts)
                .exponentialBackoff(retryInitialInterval.toMillis(), retryMultiplier, retryMaxInterval.toMillis())
                .retryOn(List.of(DataAccessResourceFailureException.class, NonTransientAiException.class))
                .build();
    }

    // ---------- 嵌入 ----------

    @Bean
    public OpenAiApi embeddingOpenAiApi(AiProperties properties) {
        return buildApi(properties.getEmbedding(), EMBEDDING_READ_TIMEOUT);
    }

    @Bean
    public SpringAiEmbeddingClient springAiEmbeddingClient(@Qualifier("embeddingOpenAiApi") OpenAiApi embeddingOpenAiApi,
                                                           AiProperties properties) {
        OpenAiEmbeddingModel embeddingModel = new OpenAiEmbeddingModel(
                embeddingOpenAiApi,
                MetadataMode.EMBED,
                OpenAiEmbeddingOptions.builder().model(properties.getEmbedding().getModel()).build(),
                RetryUtils.DEFAULT_RETRY_TEMPLATE,
                ObservationRegistry.NOOP);
        return new SpringAiEmbeddingClient(embeddingModel);
    }

    /**
     * 启动时校验嵌入维度与 {@code kb_chunk.embedding} 列一致。
     * <p>
     * 两级护栏的启动侧：平台换模型后维度变了，若不拦，旧向量和新向量混进同一列，
     * 检索会静默变差，事后极难排查。网络不通时只告警，不阻塞启动。
     * </p>
     */
    @Bean
    public Object embeddingDimensionCheck(SpringAiEmbeddingClient embeddingClient,
                                          @Qualifier("kbDataSource") DataSource kbDataSource) {
        int tableDimension;
        try {
            tableDimension = tableEmbeddingDimension(new JdbcTemplate(kbDataSource));
        } catch (Exception e) {
            log.warn("无法读取 kb_chunk.embedding 维度，跳过启动校验：{}", e.getMessage());
            return new Object();
        }
        embeddingClient.checkDimension(tableDimension);
        return new Object();
    }

    private int tableEmbeddingDimension(JdbcTemplate kbJdbc) {
        // pgvector 把维度存在 typmod 里，但偏移量随版本不同（-4 或 -8）；
        // 用 format_type 让 PostgreSQL 自己把 typmod 解析成 "vector(1536)" 再取数字，最稳。
        String type = kbJdbc.queryForObject("""
                SELECT format_type(atttypid, atttypmod)
                FROM pg_attribute
                WHERE attrelid = 'kb_chunk'::regclass AND attname = 'embedding'
                """, String.class);
        Integer dim = parseVectorDimension(type);
        if (dim == null || dim <= 0) {
            throw new IllegalStateException("kb_chunk.embedding 列维度无法识别：" + type);
        }
        return dim;
    }

    /** 从 {@code vector(1536)} 这类类型名中取维度。 */
    static Integer parseVectorDimension(String type) {
        if (type == null) {
            return null;
        }
        int left = type.indexOf('(');
        int right = type.indexOf(')', left + 1);
        if (left < 0 || right < 0) {
            return null;
        }
        try {
            return Integer.parseInt(type.substring(left + 1, right).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ---------- 重排 ----------

    @Bean
    public RerankClient rerankClient(AiProperties properties,
                                     @Value("${chat.retrieval.rerank.enabled:true}") boolean enabled,
                                     @Value("${chat.retrieval.rerank.max-chars-per-doc:2000}") int maxCharsPerDoc) {
        AiProperties.Rerank rerank = properties.getRerank();
        Duration readTimeout = rerank.getTimeout() == null ? RERANK_READ_TIMEOUT : rerank.getTimeout();
        OpenAiRerankClient client = new OpenAiRerankClient(restTemplate(readTimeout), new ObjectMapper(),
                rerank.getBaseUrl(), rerank.getApiKey(), rerank.getModel(), enabled, maxCharsPerDoc);
        log.info("Rerank: enabled={}, model={}", enabled, rerank.getModel());
        return client;
    }

    // ---------- 构造工具 ----------

    /**
     * 按一组平台配置构造 {@link OpenAiApi}，同时提供阻塞（RestClient）与非阻塞（WebClient）两条通道。
     * <p>两条通道的超时都要设：普通对话与嵌入走 RestClient，流式回答走 WebClient。</p>
     */
    private OpenAiApi buildApi(AiProperties.Endpoint endpoint, Duration defaultReadTimeout) {
        String baseUrl = trimTrailingSlash(endpoint.getBaseUrl());
        Duration readTimeout = endpoint.getTimeout() == null ? defaultReadTimeout : endpoint.getTimeout();
        Duration connectTimeout = endpoint.getConnectTimeout() == null ? CONNECT_TIMEOUT : endpoint.getConnectTimeout();
        log.info("AI 平台初始化：baseUrl={}, model={}, connectTimeout={}, readTimeout={}",
                baseUrl, endpoint.getModel(), connectTimeout, readTimeout);

        // 阻塞通道：读超时直接设在请求工厂上（JDK 的 HttpClient 不支持连接后读超时）
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout((int) connectTimeout.toMillis());
        requestFactory.setReadTimeout((int) readTimeout.toMillis());
        HttpHeaders headers = platformHeaders();
        RestClient.Builder restClientBuilder = RestClient.builder()
                .requestFactory(requestFactory)
                .defaultStatusHandler(RetryUtils.DEFAULT_RESPONSE_ERROR_HANDLER);

        // 非阻塞通道（流式）：只在有 reactor-netty 时才装配，保证 WebClient 可用
        WebClient.Builder webClientBuilder;
        try {
            var httpClient = reactor.netty.http.client.HttpClient.create().responseTimeout(readTimeout);
            webClientBuilder = WebClient.builder().clientConnector(
                    new org.springframework.http.client.reactive.ReactorClientHttpConnector(httpClient));
        } catch (NoClassDefFoundError e) {
            webClientBuilder = WebClient.builder();
        }
        webClientBuilder.defaultHeaders(h -> h.addAll(headers));

        return new OpenAiApi(baseUrl, new SimpleApiKey(endpoint.getApiKey()), headers,
                COMPLETIONS_PATH, EMBEDDINGS_PATH,
                restClientBuilder, webClientBuilder, RetryUtils.DEFAULT_RESPONSE_ERROR_HANDLER);
    }

    /**
     * 两个通道的鉴权头：OpenAiApi 构造时会对 RestClient / WebClient 的 Builder 各调用一次
     * {@code defaultHeaders(headers -> headers.addAll(apiKey + 自定义头))}，所以这里只需放自定义头，
     * 不要再自己加 Authorization，否则会拼出两个 Bearer。
     */
    private HttpHeaders platformHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private RestTemplate restTemplate(Duration readTimeout) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) CONNECT_TIMEOUT.toMillis());
        factory.setReadTimeout((int) readTimeout.toMillis());
        return new RestTemplate(factory);
    }

    private static String trimTrailingSlash(String value) {
        String base = value == null ? "" : value.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }
}
