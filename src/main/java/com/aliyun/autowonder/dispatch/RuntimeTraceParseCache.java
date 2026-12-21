package com.aliyun.autowonder.dispatch;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

/**
 * Bounded cache for parsed completed trace artifacts. Keys carry the content-addressed ossRef,
 * so a re-uploaded artifact is a new entry and stale parses fall out of the LRU budget. Concurrent
 * misses for one key parse once; an entry heavier than the whole budget is served but not retained.
 */
final class RuntimeTraceParseCache<V> {

    record Key(long tenantId, long dispatchId, String ossRef) {
        Key {
            if (ossRef == null || ossRef.isBlank()) {
                throw new IllegalArgumentException("ossRef is required");
            }
        }
    }

    private final int maxEntries;
    private final long maxBytes;
    private final ToLongFunction<? super V> weigher;
    private final LinkedHashMap<Key, V> entries = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<Key, CompletableFuture<V>> loading = new ConcurrentHashMap<>();
    private long retainedBytes;

    RuntimeTraceParseCache(int maxEntries, long maxBytes, ToLongFunction<? super V> weigher) {
        if (maxEntries <= 0 || maxBytes <= 0) {
            throw new IllegalArgumentException("cache bounds must be positive");
        }
        this.maxEntries = maxEntries;
        this.maxBytes = maxBytes;
        this.weigher = weigher;
    }

    V get(Key key, Supplier<V> loader) {
        synchronized (entries) {
            V hit = entries.get(key);
            if (hit != null) {
                return hit;
            }
        }
        CompletableFuture<V> candidate = new CompletableFuture<>();
        CompletableFuture<V> owner = loading.putIfAbsent(key, candidate);
        if (owner != null) {
            return await(owner);
        }
        try {
            V value = loader.get();
            retain(key, value);
            candidate.complete(value);
            return value;
        } catch (RuntimeException | Error failure) {
            candidate.completeExceptionally(failure);
            throw failure;
        } finally {
            loading.remove(key, candidate);
        }
    }

    private void retain(Key key, V value) {
        long weight = weightOf(value);
        if (weight > maxBytes) {
            return;
        }
        synchronized (entries) {
            entries.put(key, value);
            retainedBytes += weight;
            evict();
        }
    }

    private void evict() {
        var iterator = entries.entrySet().iterator();
        while ((entries.size() > maxEntries || retainedBytes > maxBytes) && iterator.hasNext()) {
            retainedBytes -= weightOf(iterator.next().getValue());
            iterator.remove();
        }
    }

    private long weightOf(V value) {
        return Math.max(0L, weigher.applyAsLong(value));
    }

    private static <V> V await(CompletableFuture<V> pending) {
        try {
            return pending.join();
        } catch (CompletionException failure) {
            if (failure.getCause() instanceof Error error) {
                throw error;
            }
            throw (RuntimeException) failure.getCause();
        }
    }

    int size() {
        synchronized (entries) {
            return entries.size();
        }
    }

    long retainedBytes() {
        synchronized (entries) {
            return retainedBytes;
        }
    }
}
