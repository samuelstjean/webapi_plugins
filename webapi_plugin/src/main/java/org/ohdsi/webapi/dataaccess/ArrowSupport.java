package org.ohdsi.webapi.dataaccess;

import org.apache.arrow.memory.ArrowBuf;
import org.apache.arrow.memory.BufferAllocator;
import org.apache.arrow.memory.RootAllocator;

/**
 * Whether Arrow can run in this JVM, and the memory it uses.
 *
 * Arrow keeps its data outside the Java heap and reads a private field of
 * java.nio.Buffer to do so. Since Java 17 that needs the JVM flag
 * --add-opens=java.base/java.nio=ALL-UNNAMED; without it, Arrow fails the
 * first time it allocates memory. {@link #unavailableReason()} tells, once,
 * at startup, so the plugin can fall back to JSON instead of failing requests.
 */
final class ArrowSupport {

    static final String JVM_FLAG = "--add-opens=java.base/java.nio=ALL-UNNAMED";

    /** Upper bound on the memory all Arrow responses together may hold at once. */
    private static final long MEMORY_LIMIT = 1L << 30; // 1 GiB

    private static final Object LOCK = new Object();
    private static RootAllocator root;
    private static String failure;
    private static boolean checked;

    private ArrowSupport() {
    }

    /** Null when Arrow works, otherwise why it does not. */
    static String unavailableReason() {
        synchronized (LOCK) {
            if (!checked) {
                checked = true;
                RootAllocator allocator = null;
                try {
                    allocator = new RootAllocator(MEMORY_LIMIT);
                    try (ArrowBuf probe = allocator.buffer(8)) {
                        probe.setLong(0, 1L);
                        // Writing to the network goes through nioBuffer(): the step
                        // that needs the JVM flag. Allocating alone works without it.
                        probe.nioBuffer(0, 8);
                    }
                    root = allocator;
                } catch (Throwable e) {
                    // Without the flag Arrow throws UnsupportedOperationException here,
                    // or Errors (ExceptionInInitializerError) on some JVMs.
                    failure = e.toString();
                    if (allocator != null) {
                        try {
                            allocator.close();
                        } catch (RuntimeException ignored) {
                            // Nothing more to release.
                        }
                    }
                }
            }
            return failure;
        }
    }

    /**
     * Memory for one response. Close it when the response is done: closing
     * fails if any Arrow buffer was not released, which catches leaks.
     */
    static BufferAllocator newAllocator(String name) {
        if (unavailableReason() != null) {
            throw new IllegalStateException("Arrow is not available: " + failure);
        }
        return root.newChildAllocator(name, 0, MEMORY_LIMIT);
    }
}
