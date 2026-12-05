package chunkgroups;

import chunkgroups.command.CommandRoot;
import chunkgroups.debug.SelfTest;
import chunkgroups.f06.DimensionTickBus;
import chunkgroups.f06.F06RuntimeStarted;
import chunkgroups.f06.F06RuntimeStopped;
import net.minecraft.server.MinecraftServer;

import java.util.UUID;

/** 首个 tick 初始化、命令注册与每 tick 调度。 */
public final class GroupRuntime {
    private static volatile MinecraftServer activeServer;
    private static MinecraftServer failedInitServer;
    private static UUID runtimeInstanceId;
    private static int t = 0;

    private GroupRuntime() {
    }

    /** F06 确认入口使用；未初始化或已停止返回 null。 */
    public static MinecraftServer activeServer() {
        return activeServer;
    }

    public static UUID runtimeInstanceId() {
        return runtimeInstanceId;
    }

    public static void afterTick(MinecraftServer server) {
        if (activeServer == server) {
            Groups.settleAfterTick(server);
        }
    }

    public static void onTick(MinecraftServer server) {
        if (activeServer != server) {
            if (failedInitServer == server) {
                ensureCommandsRegistered(server);
                return;
            }
            t = 0;
            chunkgroups.ext.TickThread.reset();
            try {
                chunkgroups.core.Apply.unbind();
                chunkgroups.core.OpLog.unbind();
                chunkgroups.core.Audit.bind(server);
                chunkgroups.core.Apply.bind(server.getWorldPath(
                        net.minecraft.world.level.storage.LevelResource.ROOT));
                activeServer = server;
                Groups.onServerStarted(server);
                runtimeInstanceId = UUID.randomUUID();
                DimensionTickBus.publishRuntimeStarted(
                        new F06RuntimeStarted(runtimeInstanceId, server.getTickCount()));
            } catch (Throwable e) {
                runtimeInstanceId = null;
                activeServer = null;
                failedInitServer = server;
                chunkgroups.core.Apply.unbind();
                chunkgroups.core.OpLog.unbind();
                Groups.clearRuntime();
                GroupMod.LOG.error("init failed (suppressed until reload or restart)", e);
                ensureCommandsRegistered(server);
                return;
            }
        }
        ensureCommandsRegistered(server);
        Groups.onTick(server);
        SelfTest.tick(server);
        if (++t % 200 == 0) {
            Groups.saveIfChanged();
        }
    }

    public static void onStop(MinecraftServer server) {
        if (activeServer == server) {
            try {
                Groups.save();
                if (runtimeInstanceId != null) {
                    DimensionTickBus.publishRuntimeStopped(
                            new F06RuntimeStopped(runtimeInstanceId, server.getTickCount(), "server_stopping"));
                }
            } finally {
                runtimeInstanceId = null;
                activeServer = null;
                failedInitServer = null;
                SelfTest.reset();
                chunkgroups.core.Apply.unbind();
                chunkgroups.core.OpLog.unbind();
                Groups.clearRuntime();
            }
        } else if (failedInitServer == server) {
            failedInitServer = null;
            SelfTest.reset();
            chunkgroups.core.Apply.unbind();
            chunkgroups.core.OpLog.unbind();
            Groups.clearRuntime();
        }
    }

    public static void beforeStop(MinecraftServer server) {
        if (activeServer == server) {
            Groups.settleBeforeShutdown();
        }
    }

    public static void clearInitFailure() {
        failedInitServer = null;
    }

    private static void ensureCommandsRegistered(MinecraftServer server) {
        // /reload 会重建 dispatcher，这里补注册（否则 /cg 整棵消失）
        try {
            if (server.getCommands().getDispatcher().getRoot().getChild("cg") == null) {
                CommandRoot.register(server.getCommands().getDispatcher());
                GroupMod.LOG.info("commands re-registered");
            }
        } catch (Throwable failure) {
            GroupMod.LOG.error("command re-register failed", failure);
        }
    }
}
