package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.json.JSON;

import org.springframework.stereotype.Component;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

/** 厂商固定 HTTPS 主机，禁重定向、限时限量；秘密不写诊断。 */
@Component
public class DirectoryHttpClient {
    @org.springframework.beans.factory.annotation.Autowired private DirectoryPageStore pages;
    private final HttpClient client =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();

    @SuppressWarnings("unchecked")
    public Map<String, Object> request(
            String method, String url, Map<String, Object> body, Map<String, String> headers) {
        URI uri = URI.create(url);
        if (!"https".equals(uri.getScheme())
                || !Set.of("oapi.dingtalk.com", "open.feishu.cn", "qyapi.weixin.qq.com")
                        .contains(uri.getHost())
                || uri.getUserInfo() != null
                || uri.getPort() != -1) throw DirectoryMappingService.invalid();
        boolean cacheable = !url.contains("gettoken") && !url.contains("tenant_access_token");
        String pageKey = DirectoryPageStore.requestKey(method, url, body);
        if (cacheable && pages != null) {
            String cached = pages.cached(pageKey);
            if (cached != null) return (Map<String, Object>) (Map<?, ?>) JSON.parseObject(cached);
        }
        for (int attempt = 0; attempt < 3; attempt++) {
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30));
            headers.forEach(request::header);
            if ("POST".equals(method))
                request.header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JSON.toJSONString(body)));
            else request.GET();
            try {
                var response =
                        client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
                try (var stream = response.body()) {
                    if (response.statusCode() == 429 || response.statusCode() >= 500) {
                        if (attempt == 2)
                            throw new DirectoryUpstreamException(
                                    response.statusCode() == 429
                                            ? "RATE_LIMITED"
                                            : "TEMPORARY_UPSTREAM_FAILURE",
                                    response.headers()
                                            .firstValue("Retry-After")
                                            .map(DirectoryHttpClient::retryAfter)
                                            .orElse(60L));
                        long delay =
                                response.headers()
                                        .firstValue("Retry-After")
                                        .map(DirectoryHttpClient::retryAfter)
                                        .orElse(1L << attempt);
                        if (delay > 10) throw new DirectoryUpstreamException("RATE_LIMITED", delay);
                        Thread.sleep(delay * 1000);
                        continue;
                    }
                    if (response.statusCode() == 401)
                        throw new DirectoryUpstreamException("TOKEN_EXPIRED");
                    if (response.statusCode() == 403)
                        throw new DirectoryUpstreamException("PERMISSION_DENIED");
                    if (response.statusCode() != 200) throw DirectoryMappingService.invalid();
                    byte[] bytes = stream.readNBytes(8 * 1024 * 1024 + 1);
                    if (bytes.length > 8 * 1024 * 1024) throw DirectoryMappingService.invalid();
                    String json = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                    Map<String, Object> parsed =
                            (Map<String, Object>) (Map<?, ?>) JSON.parseObject(json);
                    if (cacheable) {
                        parsed = DirectorySensitiveAttributes.cleanMap(parsed);
                        json = JSON.toJSONString(parsed);
                    }
                    if (cacheable
                            && pages != null
                            && ("0".equals(String.valueOf(parsed.get("errcode")))
                                    || "0".equals(String.valueOf(parsed.get("code")))))
                        pages.save(pageKey, json);
                    return parsed;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw DirectoryMappingService.invalid();
            } catch (IOException e) {
                throw DirectoryMappingService.invalid();
            }
        }
        throw DirectoryMappingService.invalid();
    }

    static long retryAfter(String value) {
        try {
            return Math.max(1, Long.parseLong(value));
        } catch (NumberFormatException nonNumeric) {
            try {
                return Math.max(
                        1,
                        java.time.Duration.between(
                                        java.time.Instant.now(),
                                        java.time.ZonedDateTime.parse(
                                                        value,
                                                        java.time.format.DateTimeFormatter
                                                                .RFC_1123_DATE_TIME)
                                                .toInstant())
                                .getSeconds());
            } catch (RuntimeException invalid) {
                return 60;
            }
        }
    }
}
