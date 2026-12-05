package chunkgroups.ext;

import chunkgroups.GroupMod;
import net.minecraft.server.MinecraftServer;

import java.util.StringJoiner;
import java.util.concurrent.atomic.AtomicInteger;

/** Cost and random-tick hooks share server-owned runtime state. Workers run the vanilla path. */
public enum TickThread {
    SCOPE, ENTITY, BLOCK_ENTITY, SCHEDULED, SCHEDULED_CALLBACK, INDEX, RANDOM;

    private static final boolean TRACE = Boolean.getBoolean("chunkgovernor.traceTickThreads");
    private static final int OWNER = 1;
    private static final int OTHER = 2;
    private final AtomicInteger observed = new AtomicInteger();

    public boolean allows(MinecraftServer server) {
        return server != null && allows(server.getRunningThread());
    }

    boolean allows(Thread owner) {
        if (owner == null) {
            return false;
        }
        Thread current = Thread.currentThread();
        boolean onOwner = current == owner;
        int bit = onOwner ? OWNER : OTHER;
        if ((observed.get() & bit) == 0) {
            int previous = observed.getAndUpdate(value -> value | bit);
            if ((previous & bit) == 0) {
                if (!onOwner) {
                    GroupMod.LOG.warn("Skipping ChunkGovernor {} hook on {} (server thread: {})",
                            this, current.getName(), owner.getName());
                }
                if (TRACE) {
                    String path = StackWalker.getInstance().walk(frames -> frames.skip(1).limit(12)
                            .map(frame -> frame.getClassName() + "." + frame.getMethodName())
                            .collect(java.util.stream.Collectors.joining(" <- ")));
                    GroupMod.LOG.info("ChunkGovernor tick hook {} on {}: {}", this, current.getName(), path);
                }
            }
        }
        return onOwner;
    }

    public static String summary() {
        StringJoiner owner = new StringJoiner(",", "[", "]");
        StringJoiner workers = new StringJoiner(",", "[", "]");
        for (TickThread hook : values()) {
            int seen = hook.observed.get();
            if ((seen & OWNER) != 0) {
                owner.add(hook.name());
            }
            if ((seen & OTHER) != 0) {
                workers.add(hook.name());
            }
        }
        return "tickThread=" + owner + " workerSkipped=" + workers;
    }

    public static void reset() {
        for (TickThread hook : values()) {
            hook.observed.set(0);
        }
    }
}
