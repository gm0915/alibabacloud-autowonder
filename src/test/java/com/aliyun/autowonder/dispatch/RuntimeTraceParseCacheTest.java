package com.aliyun.autowonder.dispatch;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeTraceParseCacheTest {

    private static final RuntimeTraceParseCache.Key KEY_A = new RuntimeTraceParseCache.Key(1L, 44L, "bucket/a");
    private static final RuntimeTraceParseCache.Key KEY_B = new RuntimeTraceParseCache.Key(1L, 44L, "bucket/b");
    private static final RuntimeTraceParseCache.Key KEY_C = new RuntimeTraceParseCache.Key(1L, 44L, "bucket/c");

    @Test
    void servesCachedValueWithoutReloading() {
        AtomicInteger loads = new AtomicInteger();
        RuntimeTraceParseCache<String> cache = new RuntimeTraceParseCache<>(2, 1000, value -> 10);

        assertEquals("v1", cache.get(KEY_A, () -> {
            loads.incrementAndGet();
            return "v1";
        }));
        assertEquals("v1", cache.get(KEY_A, () -> {
            loads.incrementAndGet();
            return "v2";
        }));

        assertEquals(1, loads.get());
        assertEquals(1, cache.size());
        assertEquals(10L, cache.retainedBytes());
    }

    @Test
    void keepsKeysIndependentAndEvictsLeastRecentlyUsedEntry() {
        AtomicInteger aLoads = new AtomicInteger();
        AtomicInteger bLoads = new AtomicInteger();
        RuntimeTraceParseCache<String> cache = new RuntimeTraceParseCache<>(2, 1000, value -> 10);

        cache.get(KEY_A, () -> {
            aLoads.incrementAndGet();
            return "a";
        });
        cache.get(KEY_B, () -> {
            bLoads.incrementAndGet();
            return "b";
        });
        cache.get(KEY_A, () -> {
            aLoads.incrementAndGet();
            return "a";
        });
        cache.get(KEY_C, () -> "c");
        cache.get(KEY_B, () -> {
            bLoads.incrementAndGet();
            return "b";
        });

        assertEquals(1, aLoads.get());
        assertEquals(2, bLoads.get());
        assertEquals(2, cache.size());
    }

    @Test
    void evictsEntriesBeyondTheByteBudget() {
        AtomicInteger loads = new AtomicInteger();
        RuntimeTraceParseCache<String> cache = new RuntimeTraceParseCache<>(10, 100, value -> 40);
        java.util.function.Supplier<String> loader = () -> {
            loads.incrementAndGet();
            return "v";
        };

        cache.get(KEY_A, loader);
        cache.get(KEY_B, loader);
        cache.get(KEY_C, loader);
        assertEquals(80L, cache.retainedBytes());
        assertEquals(2, cache.size());

        cache.get(KEY_A, loader);
        assertEquals(4, loads.get());
    }

    @Test
    void oversizedValueIsServedButNotRetained() {
        AtomicInteger loads = new AtomicInteger();
        RuntimeTraceParseCache<String> cache = new RuntimeTraceParseCache<>(4, 100, value -> 101);
        java.util.function.Supplier<String> loader = () -> {
            loads.incrementAndGet();
            return "large";
        };

        assertEquals("large", cache.get(KEY_A, loader));
        assertEquals("large", cache.get(KEY_A, loader));

        assertEquals(2, loads.get());
        assertEquals(0, cache.size());
        assertEquals(0L, cache.retainedBytes());
    }

    @Test
    void concurrentMissesShareOneLoad() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        RuntimeTraceParseCache<String> cache = new RuntimeTraceParseCache<>(2, 1000, value -> 10);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        var scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            Future<String> owner = pool.submit(() -> cache.get(KEY_A, () -> {
                loads.incrementAndGet();
                started.countDown();
                await(release);
                return "owner";
            }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            scheduler.schedule(release::countDown, 50, TimeUnit.MILLISECONDS);

            assertEquals("owner", cache.get(KEY_A, () -> {
                loads.incrementAndGet();
                return "waiter";
            }));
            assertEquals("owner", owner.get(5, TimeUnit.SECONDS));
            assertEquals(1, loads.get());
        } finally {
            pool.shutdownNow();
            scheduler.shutdownNow();
        }
    }

    @Test
    void failedLoadPropagatesToWaitersAndIsNotCached() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        RuntimeTraceParseCache<String> cache = new RuntimeTraceParseCache<>(2, 1000, value -> 10);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        var scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            Future<String> owner = pool.submit(() -> cache.get(KEY_A, () -> {
                loads.incrementAndGet();
                started.countDown();
                await(release);
                throw new IllegalStateException("boom");
            }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            scheduler.schedule(release::countDown, 50, TimeUnit.MILLISECONDS);

            IllegalStateException propagated = assertThrows(IllegalStateException.class,
                    () -> cache.get(KEY_A, () -> "unexpected"));
            assertEquals("boom", propagated.getMessage());
            ExecutionException ownerFailure = assertThrows(ExecutionException.class,
                    () -> owner.get(5, TimeUnit.SECONDS));
            assertInstanceOf(IllegalStateException.class, ownerFailure.getCause());
            assertEquals(1, loads.get());
            assertEquals(0, cache.size());
        } finally {
            pool.shutdownNow();
            scheduler.shutdownNow();
        }
    }

    @Test
    void errorLoadPropagatesToWaitersAsIs() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        RuntimeTraceParseCache<String> cache = new RuntimeTraceParseCache<>(2, 1000, value -> 10);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        var scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            Future<String> owner = pool.submit(() -> cache.get(KEY_A, () -> {
                started.countDown();
                await(release);
                throw new AssertionError("fatal");
            }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            scheduler.schedule(release::countDown, 50, TimeUnit.MILLISECONDS);

            assertThrows(AssertionError.class, () -> cache.get(KEY_A, () -> "unexpected"));
            ExecutionException ownerFailure = assertThrows(ExecutionException.class,
                    () -> owner.get(5, TimeUnit.SECONDS));
            assertInstanceOf(AssertionError.class, ownerFailure.getCause());
        } finally {
            pool.shutdownNow();
            scheduler.shutdownNow();
        }
    }

    @Test
    void failedLoadIsRetriedOnTheNextRequest() {
        AtomicInteger loads = new AtomicInteger();
        RuntimeTraceParseCache<String> cache = new RuntimeTraceParseCache<>(2, 1000, value -> 10);

        assertThrows(IllegalStateException.class, () -> cache.get(KEY_A, () -> {
            loads.incrementAndGet();
            throw new IllegalStateException("transient");
        }));
        assertEquals("recovered", cache.get(KEY_A, () -> {
            loads.incrementAndGet();
            return "recovered";
        }));

        assertEquals(2, loads.get());
        assertEquals(1, cache.size());
    }

    @Test
    void rejectsInvalidBoundsAndBlankKeys() {
        assertThrows(IllegalArgumentException.class, () -> new RuntimeTraceParseCache<String>(0, 10, value -> 1));
        assertThrows(IllegalArgumentException.class, () -> new RuntimeTraceParseCache<String>(1, 0, value -> 1));
        assertThrows(IllegalArgumentException.class, () -> new RuntimeTraceParseCache.Key(1L, 2L, null));
        assertThrows(IllegalArgumentException.class, () -> new RuntimeTraceParseCache.Key(1L, 2L, " "));
        assertEquals("ref", new RuntimeTraceParseCache.Key(1L, 2L, "ref").ossRef());
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timeout");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }
}
