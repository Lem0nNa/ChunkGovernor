package chunkgroups.command;

import chunkgroups.Groups;
import chunkgroups.TestBootstrap;
import chunkgroups.core.Audit;
import chunkgroups.core.GroupStore;
import chunkgroups.core.Teams;
import chunkgroups.core.Undo;
import chunkgroups.execution.minecraft.DimStore;
import chunkgroups.execution.minecraft.LevelRegistry;
import chunkgroups.logic.ChunkGroup;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F01-R1 回归：{@code /cg createfill} 必须在建组之前拒绝超限选区。
 *
 * <p>为什么这不是"只测面积辅助函数"：本测试通过 Brigadier 真实执行
 * {@link ExtraCommands#createFill()} 的 {@code executes} 分支，并检查命令执行后的
 * 组注册表、审计内存、撤销栈、持久化文件与时间戳。旧实现会先 {@code Groups.create}
 * （立即写一条 create 审计）、再 {@code addRect} 拒绝、再 {@code delete + save}，
 * 因此旧实现会在"审计条数"和"文件 mtime"上留下可观察副作用；修复后两者都不变。
 *
 * <p>隔离手段：测试不启动服务端，而是构造一个只承载维度的假 {@code ServerLevel}
 * （{@code Unsafe.allocateInstance} + 反射设置 {@code Level.dimension}），把它放进
 * {@code LevelRegistry}。{@code createfill} 的填充路径只查"维度是否已加载"，
 * 不访问区块/票，因此这个假对象足够验证命令级副作用。限制见 REVIEW.md。
 */
class CreateFillPrecheckTest {

    static {
        TestBootstrap.ensure();
    }

    @TempDir
    Path tempDir;

    private GroupStore store;
    private LevelRegistry levels;
    private ServerLevel level;
    private RecordingSource source;
    private Path saveFile;

    private void prepare() throws Exception {
        store = (GroupStore) staticField(Groups.class, "STORE").get(null);
        levels = (LevelRegistry) staticField(Groups.class, "LEVELS").get(null);
        levels.clear();
        level = fakeOverworld();
        levelMap().put("minecraft:overworld", level);

        saveFile = tempDir.resolve("chunkgroups.json");
        store.init(saveFile);
        store.load();
        store.create("seed", "minecraft:overworld");
        store.save();
        Undo.clear();
        source = new RecordingSource();
    }

    private static Field staticField(Class<?> owner, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @SuppressWarnings("unchecked")
    private Map<String, ServerLevel> levelMap() throws Exception {
        Field field = staticField(LevelRegistry.class, "levels");
        return (Map<String, ServerLevel>) field.get(levels);
    }

    private DimStore dims() throws Exception {
        return (DimStore) staticField(Groups.class, "DIMS").get(null);
    }

    private static ServerLevel fakeOverworld() throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        ServerLevel fake = (ServerLevel) unsafeClass.getMethod("allocateInstance", Class.class)
                .invoke(unsafe, ServerLevel.class);
        Field dimension = staticField(Level.class, "dimension");
        dimension.set(fake, Level.OVERWORLD);
        return fake;
    }

    private CommandSourceStack stack() {
        return stack(PermissionSet.ALL_PERMISSIONS);
    }

    private CommandSourceStack stack(PermissionSet permissions) {
        return new CommandSourceStack(source, Vec3.ZERO, Vec2.ZERO, level,
                permissions, "tester", Component.literal("tester"), null, null);
    }

    private static int run(String command, CommandSourceStack stack) throws Exception {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        dispatcher.register(ExtraCommands.createFill());
        return dispatcher.execute(command, stack);
    }

    @Test
    @DisplayName("超限选区：在建组之前拒绝，不产生组/审计/撤销/写盘")
    void rejectsOversizedSelectionBeforeCreatingGroup() throws Exception {
        prepare();
        byte[] before = Files.readAllBytes(saveFile);
        long modifiedBefore = Files.getLastModifiedTime(saveFile).toMillis();
        int auditsBefore = Audit.size();
        Set<UUID> serverMembersBefore = Set.copyOf(Teams.serverTeam().members);

        int result = run("createfill huge 0 0 100000 100000", stack());

        assertEquals(0, result, "超限必须失败");
        assertTrue(source.text().contains("区域太大"), "必须给出面积超限提示，实际：" + source.text());
        assertNull(store.get("huge"), "非法选区不能留下新组");
        assertEquals(1, store.size(), "注册表里只能有测试预置的 seed");
        assertEquals(1, Groups.all().size());
        assertEquals(serverMembersBefore, Set.copyOf(Teams.serverTeam().members),
                "非法选区不能改变队伍成员关系");
        assertTrue(dims().running("minecraft:overworld").isEmpty(),
                "非法选区不能创建区块票");
        assertTrue(dims().gated("minecraft:overworld").isEmpty(),
                "非法选区不能改变门控运行状态");
        assertEquals(auditsBefore, Audit.size(), "不能产生建组/删组审计");
        assertNull(Undo.pop("console", true), "不能压入撤销记录");
        assertArrayEquals(before, Files.readAllBytes(saveFile), "持久化内容不能变化");
        assertEquals(modifiedBefore, Files.getLastModifiedTime(saveFile).toMillis(),
                "不能发生写盘（文件 mtime 不能变化）");
    }

    @Test
    @DisplayName("合法选区：建组、填充与撤销仍正常")
    void acceptsValidSelectionAndUndoStillWorks() throws Exception {
        prepare();

        int result = run("createfill good 0 0 1 1", stack());

        assertEquals(1, result, "合法选区必须成功，实际消息：" + source.text());
        ChunkGroup group = store.get("good");
        assertNotNull(group, "合法选区必须创建组");
        assertEquals(4, group.chunkCount(), "2×2 闭区间应填充 4 格");
        for (int x = 0; x <= 1; x++) {
            for (int z = 0; z <= 1; z++) {
                assertTrue(group.containsChunk(x, z), "缺少区块 " + x + "," + z);
            }
        }
        assertTrue(new String(Files.readAllBytes(saveFile), StandardCharsets.UTF_8)
                .contains("\"good\""), "成功路径必须落盘");

        int denied = run("createfill denied 0 0 1 1", stack(PermissionSet.NO_PERMISSIONS));
        assertEquals(0, denied, "无权限的非玩家命令源不得建组");
        assertNull(store.get("denied"), "被拒绝的请求不得创建组");

        Undo.Entry entry = Undo.pop("console", true);
        assertNotNull(entry, "成功路径必须压入撤销记录");
        // 撤销时组所在维度必须已卸载，否则会去碰假 level 的票/区块缓存。
        levels.clear();
        entry.revert().run();

        assertNull(store.get("good"), "撤销必须删除 createfill 建的组");
        assertEquals(1, store.size(), "撤销后只剩 seed");
        assertTrue(!new String(Files.readAllBytes(saveFile), StandardCharsets.UTF_8)
                .contains("\"good\""), "撤销后持久化内容也必须移除 good");
    }

    /** 记录命令反馈；{@code sendSystemMessage} 是 CommandSupport.fail 的落点。 */
    private static final class RecordingSource implements CommandSource {
        private final List<String> messages = new ArrayList<>();

        String text() {
            return String.join(" | ", messages);
        }

        @Override
        public void sendSystemMessage(Component message) {
            messages.add(message.getString());
        }

        @Override
        public boolean acceptsSuccess() {
            return true;
        }

        @Override
        public boolean acceptsFailure() {
            return true;
        }

        @Override
        public boolean shouldInformAdmins() {
            return false;
        }
    }
}
