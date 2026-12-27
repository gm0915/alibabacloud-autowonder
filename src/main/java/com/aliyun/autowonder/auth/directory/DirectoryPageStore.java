package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.json.JSON;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;
import java.util.Map;
import java.util.UUID;

@Service
public class DirectoryPageStore {
    private record Scope(Long sourceId, String generation) {}

    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
    private final DirectoryPageDao dao;
    private final DirectoryWriteDao writes;

    public DirectoryPageStore(DirectoryPageDao dao, DirectoryWriteDao writes) {
        this.dao = dao;
        this.writes = writes;
    }

    @Transactional
    public String begin(Long source, Long version) {
        writes.lockSource(source);
        var old = dao.session(source);
        if (old != null
                && "READING".equals(old.get("status"))
                && ((Number) old.get("config_version")).longValue() == version
                && ((Date) old.get("expires_at")).after(new Date()))
            return old.get("generation").toString();
        if (old != null) dao.clear(old.get("generation").toString());
        String generation = UUID.randomUUID().toString();
        dao.start(source, version, generation);
        return generation;
    }

    static void activate(Long source, String generation) {
        CURRENT.set(new Scope(source, generation));
    }

    static void clearContext() {
        CURRENT.remove();
    }

    public String cached(String key) {
        Scope scope = CURRENT.get();
        return scope == null
                ? null
                : dao.page(scope.generation(), DirectoryConfigurationService.digest(key));
    }

    @Transactional
    public void save(String key, String response) {
        Scope scope = CURRENT.get();
        if (scope == null) return;
        int inserted =
                dao.save(scope.generation(), DirectoryConfigurationService.digest(key), response);
        if (inserted > 0
                && dao.increment(
                                scope.generation(),
                                response.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                        != 1) throw DirectoryMappingService.invalid();
    }

    @Transactional
    public void complete(Long source, String generation) {
        writes.lockSource(source);
        dao.complete(source, generation);
        dao.clear(generation);
    }

    @Transactional
    public void discardCurrent() {
        Scope scope = CURRENT.get();
        if (scope != null) dao.clear(scope.generation());
    }

    @Transactional
    public void completeCurrent() {
        Scope scope = CURRENT.get();
        if (scope != null) complete(scope.sourceId(), scope.generation());
    }

    static String requestKey(String method, String url, Map<String, Object> body) {
        String sanitized =
                url.replaceAll("(?i)(access_token|appsecret|corpsecret)=[^&]*", "$1=REDACTED");
        return method + ":" + sanitized + ":" + (body == null ? "" : JSON.toJSONString(body));
    }
}
