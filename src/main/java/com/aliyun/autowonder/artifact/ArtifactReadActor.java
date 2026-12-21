package com.aliyun.autowonder.artifact;

import java.util.function.Supplier;

/** Server-authenticated DISPATCH calls must never fall back to their owner's human privileges. */
public final class ArtifactReadActor {
    private static final ThreadLocal<Boolean> DISPATCH = new ThreadLocal<>();

    private ArtifactReadActor() {}

    public static boolean isDispatchActor() {
        return Boolean.TRUE.equals(DISPATCH.get());
    }

    public static <T> T withDispatchActor(Supplier<T> read) {
        Boolean previous = DISPATCH.get();
        DISPATCH.set(true);
        try {
            return read.get();
        } finally {
            if (previous == null) {
                DISPATCH.remove();
            } else {
                DISPATCH.set(previous);
            }
        }
    }
}
