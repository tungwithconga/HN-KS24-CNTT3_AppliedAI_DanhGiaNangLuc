package vn.rikkei.libra.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.rikkei.libra.common.BusinessException;

/**
 * Gọi API Chat Completions kiểu OpenAI. Mọi cấu hình lấy từ llm.* (biến môi trường), không viết cứng khoá.
 * Lỗi mạng, HTTP 4xx/5xx, quá thời gian -> 503 AI_UNAVAILABLE. Không bao giờ đưa khoá vào log hay thông báo lỗi.
 */
@Component
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);
    private static final long MAX_RETRY_AFTER_SECONDS = 3;
    private static final long DEFAULT_RETRY_AFTER_SECONDS = 1;

    private final ObjectMapper om;
    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final int timeoutSeconds;
    private final HttpClient http;

    public LlmClient(ObjectMapper om,
                     @Value("${llm.base-url}") String baseUrl,
                     @Value("${llm.api-key:}") String apiKey,
                     @Value("${llm.model}") String model,
                     @Value("${llm.timeout-seconds:20}") int timeoutSeconds) {
        this.om = om;
        String url = baseUrl == null ? "" : baseUrl.trim();
        this.baseUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = model;
        this.timeoutSeconds = timeoutSeconds > 0 ? timeoutSeconds : 20;
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(this.timeoutSeconds))
                .build();
    }

    public String model() {
        return model;
    }

    /**
     * Gửi một tin system và một tin user, trả về choices[0].message.content.
     * Trả null nếu HTTP 200 nhưng phong bì phản hồi không có content dạng chuỗi (coi như đầu ra hỏng).
     */
    public String chat(String systemPrompt, String userPrompt) {
        String body = buildBody(systemPrompt, userPrompt);
        HttpResponse<String> res = send(body);
        if (res.statusCode() == 429) {
            long waitSeconds = retryAfterSeconds(res);
            log.warn("LLM trả 429, chờ {} giây rồi thử lại một lần", waitSeconds);
            sleepSeconds(waitSeconds);
            res = send(body);
        }
        if (res.statusCode() < 200 || res.statusCode() >= 300) {
            log.warn("LLM trả HTTP {}", res.statusCode());
            throw unavailable();
        }
        return extractContent(res.body());
    }

    private String buildBody(String systemPrompt, String userPrompt) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("temperature", 0.2);
        body.put("response_format", Map.of("type", "json_object"));
        body.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)));
        try {
            return om.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw unavailable();
        }
    }

    private HttpResponse<String> send(String body) {
        CompletableFuture<HttpResponse<String>> future;
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            future = http.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            log.warn("llm.base-url không hợp lệ: {}", baseUrl);
            throw unavailable();
        }
        // HttpRequest.timeout chỉ giới hạn tới lúc nhận header; get(timeout) giới hạn cả lúc đọc body.
        try {
            return future.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            log.warn("LLM quá thời gian {} giây", timeoutSeconds);
            throw unavailable();
        } catch (ExecutionException e) {
            log.warn("Không gọi được LLM: {}", e.getCause() == null ? e.toString() : e.getCause().toString());
            throw unavailable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw unavailable();
        }
    }

    private String extractContent(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return null;
        }
        try {
            JsonNode content = om.readTree(responseBody)
                    .path("choices").path(0).path("message").path("content");
            return content.isTextual() ? content.asText() : null;
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private static long retryAfterSeconds(HttpResponse<String> res) {
        return res.headers().firstValue("Retry-After")
                .map(v -> {
                    try {
                        return Long.parseLong(v.trim());
                    } catch (NumberFormatException e) {
                        return DEFAULT_RETRY_AFTER_SECONDS;
                    }
                })
                .map(s -> Math.max(0, Math.min(MAX_RETRY_AFTER_SECONDS, s)))
                .orElse(DEFAULT_RETRY_AFTER_SECONDS);
    }

    private static void sleepSeconds(long seconds) {
        try {
            Thread.sleep(seconds * 1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        }
    }

    private static BusinessException unavailable() {
        return new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE",
                "Dịch vụ AI tạm thời không phản hồi");
    }
}
