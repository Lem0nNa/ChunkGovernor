package chunkgroups.debug;

import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;

import chunkgroups.GroupMod;
import chunkgroups.Groups;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * 自测：运行 → 冻结 → 恢复，验证冻结期间方块实体完全停住、恢复后继续。
 *
 * <p>用熔炉而不是掉落物：方块实体只依赖“区块是否在方块 tick 范围”，
 * 不受“实体区块是否已进入 ticking”这类时序影响，结果确定。
 * 全部走真实状态机（ALWAYS / PAUSED / ALWAYS）。
 */
public final class SelfTest {
    private static boolean running = false;
    private static int step = 0;
    private static int wait = 0;
    private static ServerLevel level;
    private static ChunkGroup group;
    private static BlockPos furnacePos;
    private static int cookRunning;
    private static int cookFrozen;
    private static int cookResumed;
    private static boolean furnacePlaced;
    private static int resumeRetries;
    private static int cookWaitTicks;
    private static boolean levelOk;
    private static boolean frozenOk;
    private static boolean resumedOk;

    private static final int CX = 400;
    private static final int CZ = 400;
    private static final int FY = 100;

    private SelfTest() {
    }

    private static void log(String message) {
        GroupMod.LOG.info("[SELFTEST] " + message);
    }

    public static void reset() {
        running = false;
        level = null;
        group = null;
        furnacePos = null;
    }

    private static boolean chunkLoaded() {
        return level.getChunkSource().hasChunk(CX, CZ);
    }

    private static int cookTime() {
        BlockEntity blockEntity = level.getBlockEntity(furnacePos);
        if (blockEntity == null) {
            return -1;
        }
        CompoundTag tag = blockEntity.saveWithFullMetadata(level.registryAccess());
        return tag.getIntOr("cooking_time_spent", -1);
    }

    private static void placeFurnace() {
        level.setBlock(furnacePos, Blocks.FURNACE.defaultBlockState(), 3);
        BlockEntity blockEntity = level.getBlockEntity(furnacePos);
        if (blockEntity instanceof Container container) {
            container.setItem(0, new ItemStack(Items.RAW_IRON, 64));
            container.setItem(1, new ItemStack(Items.COAL, 64));
        }
    }

    public static void start(MinecraftServer server) {
        if (running) {
            return;
        }
        running = true;
        step = 0;
        wait = 40;
        furnacePlaced = false;
        resumeRetries = 0;
        cookWaitTicks = 0;
        level = server.overworld();
        // 如果上次残留了同名组：先切回 NORMAL（释放票据）再删，直接 delete 会留下悬空票据，
        // 进而让该级别的方块实体 ticker 表失配（实测：全场方块实体停 tick）。
        ChunkGroup old = Groups.get("selftest");
        if (old != null) {
            Groups.setStateQuiet(old, GroupMode.NORMAL);
            Groups.delete("selftest");
        }
        furnacePos = new BlockPos(CX * 16 + 8, FY, CZ * 16 + 8);
        group = Groups.create("selftest", Groups.dim(level));
        group.addChunk(CX, CZ);
        String err = Groups.setStateQuiet(group, GroupMode.ALWAYS);
        if (err != null) {
            log("RESULT FAIL 无法切换至 ALWAYS: " + err);
            cleanup();
            running = false;
            return;
        }
        level.getChunk(CX, CZ);
        log("started chunk=" + CX + "," + CZ + " loaded=" + chunkLoaded());
    }

    public static void tick(MinecraftServer server) {
        if (!running) {
            return;
        }
        if (wait > 0) {
            wait--;
            return;
        }
        try {
            switch (step) {
                case 0 -> {
                    if (!group.runtime.active) {
                        if (++cookWaitTicks > 120) {
                            log("RESULT FAIL 等待组激活超时");
                            cleanup();
                            running = false;
                            return;
                        }
                        wait = 5;
                        return;
                    }
                    // 必须等区块真正进入 ENTITY_TICKING 再放熔炉：
                    // 在 33 状态下放置的方块实体不会被登记进 ticker 列表，之后也不会自愈。
                    String status = level.getChunkSource().hasChunk(CX, CZ)
                            ? String.valueOf(level.getChunk(CX, CZ).getFullStatus()) : "UNLOADED";
                    if (!"ENTITY_TICKING".equals(status)) {
                        if (++cookWaitTicks > 120) {
                            log("RESULT FAIL 等待 ENTITY_TICKING 超时: " + status);
                            cleanup();
                            running = false;
                            return;
                        }
                        wait = 5;
                        return;
                    }
                    if (!furnacePlaced) {
                        placeFurnace();
                        furnacePlaced = true;
                        log("furnace placed at " + furnacePos + " status=" + status);
                        wait = 20;
                        return;
                    }
                    if (++cookWaitTicks > 300) {
                        log("RESULT FAIL 熔炉未开始燃烧（方块实体没有 tick）");
                        cleanup();
                        running = false;
                        return;
                    }
                    cookRunning = cookTime();
                    if (cookRunning <= 0) {
                        wait = 20;
                        return;
                    }
                    log("running cook=" + cookRunning + " level=" + chunkLoaded());
                    Groups.setStateQuiet(group, GroupMode.PAUSED);
                    wait = 10;
                    step = 1;
                }
                case 1 -> {
                    // 门控模式有 40 tick 宽限，等真正冻结后再取基准
                    if (!group.runtime.holding) {
                        if (++cookWaitTicks > 400) {
                            log("RESULT FAIL 等待冻结超时");
                            cleanup();
                            running = false;
                            return;
                        }
                        wait = 10;
                        return;
                    }
                    cookFrozen = cookTime();
                    log("frozen baseline cook=" + cookFrozen + " holding=true");
                    wait = 60;
                    step = 2;
                }
                case 2 -> {
                    int now = cookTime();
                    frozenOk = now == cookFrozen;
                    log("frozen cook=" + now + " delta=" + (now - cookFrozen)
                            + " -> frozen=" + frozenOk);
                    Groups.setStateQuiet(group, GroupMode.ALWAYS);
                    wait = 60;
                    step = 3;
                }
                case 3 -> {
                    cookResumed = cookTime();
                    resumedOk = cookResumed != cookFrozen;
                    if (!resumedOk && resumeRetries < 3) {
                        resumeRetries++;
                        log("resume retry " + resumeRetries + " cook=" + cookResumed);
                        wait = 40;
                        return;
                    }
                    levelOk = chunkLoaded();
                    log("resumed cook=" + cookResumed + " advanced=" + resumedOk
                            + " loaded=" + levelOk);
                    boolean pass = levelOk && frozenOk && resumedOk;
                    log("RESULT " + (pass ? "PASS" : "FAIL")
                            + " levelOk=" + levelOk + " frozen=" + frozenOk
                            + " resumed=" + resumedOk);
                    cleanup();
                    running = false;
                }
                default -> {
                }
            }
        } catch (Throwable t) {
            log("ERROR " + t);
            t.printStackTrace();
            cleanup();
            running = false;
        }
    }

    private static void cleanup() {
        try {
            if (level != null && furnacePlaced && furnacePos != null) {
                level.setBlock(furnacePos, Blocks.AIR.defaultBlockState(), 3);
            }
            // 先把组切回 NORMAL（走正常的票据释放路径），再删组；
            // 不要额外调用 clearTickets：直接摘票会让区块的 ticker 表失配，
            // 方块实体会在整个级别里停止 tick（实测）。
            if (group != null) {
                Groups.setStateQuiet(group, GroupMode.NORMAL);
            }
            if (Groups.get("selftest") != null) {
                Groups.delete("selftest");
            }
            Groups.save();
            log("cleanup done");
        } catch (Throwable t) {
            log("cleanup error " + t);
        }
    }
}

