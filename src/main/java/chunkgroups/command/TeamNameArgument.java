package chunkgroups.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;

/**
 * 队伍名工具（不是自定义 ArgumentType）。
 *
 * <p>服务端模组的命令树会发给原版客户端；自定义参数类型如果客户端没有注册，
 * 会在 {@code ClientboundCommandsPacket} 处报 "Unrecognized argument type"。
 * 所以命令参数统一使用原版 {@link StringArgumentType#string()}，这里只负责：
 * <ul>
 *   <li>给 UI 生成命令时，把 {@code @名字}/带空格的名字加引号；</li>
 *   <li>命令侧从原版参数取字符串。</li>
 * </ul>
 */
public final class TeamNameArgument {
    private TeamNameArgument() {
    }

    /** 原版 string 参数取值。 */
    public static String get(CommandContext<CommandSourceStack> ctx, String name) {
        return StringArgumentType.getString(ctx, name);
    }

    /**
     * UI 命令里的队伍名：普通名字原样；{@code @名字}、空格、引号、反斜杠时加双引号。
     * 例：{@code @Press -> "@Press"}，{@code team -> team}。
     */
    public static String quote(String name) {
        if (name == null || name.isEmpty()) {
            return "\"\"";
        }
        if (name.matches("[0-9A-Za-z_.\\-+]+")) {
            return name;
        }
        return "\"" + name.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}