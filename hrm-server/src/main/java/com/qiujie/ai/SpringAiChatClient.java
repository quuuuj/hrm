package com.qiujie.ai;

import org.springframework.ai.chat.messages.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.lang.Nullable;

import java.util.List;
import java.util.function.Consumer;

/**
 * {@link com.qiujie.ai.ChatClient} 的 Spring AI 实现。
 * <p>
 * 底层的 {@link ChatClient} 由 {@link AiConfig} 按 {@code ai.chat.*} 手动构造并注入，
 * 不走 Spring AI 自动装配——后者无法给对话和嵌入分别指定平台地址。
 * </p>
 */
public class SpringAiChatClient implements com.qiujie.ai.ChatClient {

    private static final Logger log = LoggerFactory.getLogger(SpringAiChatClient.class);

    private final ChatClient chatClient;

    public SpringAiChatClient(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    @Override
    @Nullable
    public String chat(List<Message> historyMessages, String userMessage, @Nullable String systemPrompt) {
        try {
            var spec = chatClient.prompt()
                    .messages(historyMessages == null ? List.of() : historyMessages)
                    .user(userMessage);
            if (systemPrompt != null && !systemPrompt.isBlank()) {
                spec = spec.system(s -> s.text(systemPrompt));
            }
            String content = spec.call().content();
            return (content == null || content.isBlank()) ? null : content;
        } catch (Exception e) {
            log.error("ChatClient.chat failed", e);
            return null;
        }
    }

    @Override
    @Nullable
    public String chatStream(List<Message> historyMessages, String userMessage, @Nullable String systemPrompt,
                             Consumer<String> onDelta) {
        StringBuilder answer = new StringBuilder();
        try {
            var spec = chatClient.prompt()
                    .messages(historyMessages == null ? List.of() : historyMessages)
                    .user(userMessage);
            if (systemPrompt != null && !systemPrompt.isBlank()) {
                spec = spec.system(s -> s.text(systemPrompt));
            }
            for (String delta : spec.stream().content().toIterable()) {
                if (delta == null || delta.isEmpty()) {
                    continue;
                }
                answer.append(delta);
                onDelta.accept(delta);
            }
        } catch (Exception e) {
            // 已推送的片段用户已经看到，返回半成品由上层决定如何收尾，避免界面与库内不一致
            if (answer.length() == 0) {
                log.error("ChatClient.chatStream failed", e);
                return null;
            }
            log.warn("ChatClient.chatStream interrupted after {} chars: {}", answer.length(), e.getMessage());
        }
        return answer.length() == 0 ? null : answer.toString();
    }

    @Override
    @Nullable
    public String call(String prompt) {
        try {
            String content = chatClient.prompt()
                    .user(prompt)
                    .call()
                    .content();
            return (content == null || content.isBlank()) ? null : content.trim();
        } catch (Exception e) {
            log.warn("ChatClient.call failed: {}", e.getMessage());
            return null;
        }
    }
}
