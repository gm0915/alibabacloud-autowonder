package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.json.JSON;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

/** Keep the original bean name. OkHttp can connect using exactly the addresses checked by its DNS hook. */
@Service
public class JdkFederationHttpTransport implements FederationHttpTransport {
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private final FederationEndpointPolicy endpoints;
    private final OkHttpClient trusted;
    private final OkHttpClient direct;

    @Autowired
    public JdkFederationHttpTransport(FederationProperties properties) {
        this(properties, new OkHttpClient());
    }

    JdkFederationHttpTransport(FederationProperties properties, OkHttpClient base) {
        endpoints = new FederationEndpointPolicy(properties);
        Duration timeout = Duration.ofSeconds(Math.max(1, properties.getHttpTimeoutSeconds()));
        trusted = base.newBuilder()
                .connectTimeout(timeout)
                .readTimeout(timeout)
                .writeTimeout(timeout)
                .callTimeout(timeout)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                // Reject non-2xx before OkHttp can follow a 503 Retry-After: 0 response.
                // Even with connection retries disabled, that follow-up could replay a code.
                .addNetworkInterceptor(chain -> {
                    Response response = chain.proceed(chain.request());
                    if (response.isSuccessful()) return response;
                    try (response) {
                        throw new IOException("federation endpoint returned status " + response.code());
                    }
                })
                .build();
        direct = trusted.newBuilder()
                .proxy(Proxy.NO_PROXY)
                .dns(host -> {
                    var addresses = base.dns().lookup(host);
                    if (addresses.isEmpty()) throw new UnknownHostException("identity endpoint DNS resolution failed");
                    for (InetAddress address : addresses) requirePublic(address);
                    return addresses;
                })
                .build();
    }

    @Override
    public String get(String url, Map<String, String> headers) throws IOException {
        return send(url, new Request.Builder().get(), headers);
    }

    @Override
    public String postForm(String url, Map<String, String> form, Map<String, String> headers) throws IOException {
        String body = (form == null ? Map.<String, String>of() : form).entrySet().stream()
                .filter(entry -> entry.getValue() != null)
                .map(entry -> urlEncode(entry.getKey()) + "=" + urlEncode(entry.getValue()))
                .collect(Collectors.joining("&"));
        return send(url, new Request.Builder()
                .header("Accept", "application/json")
                .post(body(body, "application/x-www-form-urlencoded")), headers);
    }

    @Override
    public String postJson(String url, Map<String, ?> body, Map<String, String> headers) throws IOException {
        return send(url, new Request.Builder().post(body(JSON.toJSONString(body), "application/json")), headers);
    }

    private static RequestBody body(String text, String mediaType) {
        return RequestBody.create(text.getBytes(StandardCharsets.UTF_8), MediaType.get(mediaType));
    }

    private static void requirePublic(InetAddress address) throws UnknownHostException {
        if (FederationEndpointPolicy.restrictedHttpAddress(address)) {
            throw new UnknownHostException("private identity endpoint is not allowlisted");
        }
    }

    private String send(String url, Request.Builder builder, Map<String, String> headers) throws IOException {
        URI uri;
        try {
            uri = FederationProtocolSettings.https(url);
        } catch (BizException e) {
            throw new IOException("invalid federation HTTPS endpoint", e);
        }
        HttpUrl target = HttpUrl.get(uri);
        String host = uri.getHost();
        // HttpUrl canonicalizes IPv6 literals, including IPv4-mapped IPv6.
        if (target == null || (!host.startsWith("[") && !host.equalsIgnoreCase(target.host()))) {
            throw new IOException("invalid federation HTTPS endpoint");
        }
        boolean allowlisted = endpoints.trustedHttpHost(host);
        // Some client versions connect to IP literals without invoking the DNS hook.
        if (!allowlisted && (host.startsWith("[") || host.matches("[0-9.]+"))) {
            requirePublic(InetAddress.getByName(host));
        }
        // CONNECT and SOCKS can resolve the target remotely. Never silently bypass an operator's proxy.
        if (!allowlisted && trusted.proxySelector().select(uri).stream()
                .anyMatch(proxy -> proxy.type() != Proxy.Type.DIRECT)) {
            throw new IOException("federation proxy requires an allowlisted endpoint");
        }
        if (headers != null) headers.forEach(builder::addHeader);
        // HTTP/1.0 IdPs can close after a length-delimited response without announcing it.
        // Avoid a stale socket on the next request without replaying an authorization code.
        builder.header("Connection", "close");
        Call call = (allowlisted ? trusted : direct).newCall(builder.url(target).build());
        return execute(call);
    }

    private String execute(Call call) throws IOException {
        var result = new CompletableFuture<String>();
        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                result.completeExceptionally(e);
            }

            @Override
            public void onResponse(Call call, Response response) {
                try (response) {
                    byte[] bytes = response.body().byteStream().readNBytes(MAX_BYTES + 1);
                    if (bytes.length > MAX_BYTES) throw new IOException("federation endpoint response exceeds size limit");
                    result.complete(new String(bytes, StandardCharsets.UTF_8));
                } catch (IOException | RuntimeException e) {
                    result.completeExceptionally(e);
                }
            }
        });
        try {
            // OkHttp's call timeout starts after an asynchronous call leaves its dispatcher queue.
            return result.get(direct.callTimeoutMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            call.cancel();
            throw new SocketTimeoutException("federation http call timed out");
        } catch (InterruptedException e) {
            call.cancel();
            Thread.currentThread().interrupt();
            throw new IOException("federation http call interrupted", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException failure) throw failure;
            throw new IOException("federation http call failed", e.getCause());
        }
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
