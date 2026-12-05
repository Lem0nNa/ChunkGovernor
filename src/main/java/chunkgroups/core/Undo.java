package chunkgroups.core;

import chunkgroups.logic.ChunkGroup;

import chunkgroups.Groups;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.UUID;

/**
 * 简易撤销栈：每个会改区块集合/状态的操作压入一个“还原动作”。
 *
 * <p>只保留最近 20 条、全局共享；{@code /cg undo} 撤销最近一条（OP）或自己/本队最近一条（玩家）。
 */
public final class Undo {
    /** scope 的语义，避免用布尔值“猜”它是组名还是队名。 */
    public enum ScopeType {
        /** 没有 scope：只按 actor 匹配（区块增删、批量、复制/合并）。 */
        NONE,
        ADMIN,
        ACTOR_GROUP,
        /** scope 是组名：用于状态/速度等仍存在的组，解析到组所属队伍。 */
        GROUP,
        /** scope 是队名：用于删组等“组已经不存在”的操作。 */
        TEAM
    }

    public record Entry(String actor, String scope, ScopeType scopeType, String description,
                        Runnable revert, UUID actorId, ChunkGroup group, Teams.Team sourceTeam) {
        public Entry(String actor, String scope, ScopeType scopeType, String description, Runnable revert) {
            this(actor, scope, scopeType, description, revert, null, null, null);
        }
    }

    /** The action made no lasting change and can be retried with the same entry. */
    public static final class RetryLater extends RuntimeException {
        public RetryLater(String message) {
            super(message);
        }
    }

    private static final Deque<Entry> STACK = new ArrayDeque<>();
    private static final int KEEP = 20;

    private Undo() {
    }

    public static void push(String actor, String description, Runnable revert) {
        push(actor, null, ScopeType.NONE, description, revert);
    }

    /** 组级操作：scope 是组名，队内成员可以撤销。 */
    public static void push(String actor, String groupName, String description, Runnable revert) {
        push(actor, groupName, ScopeType.ACTOR_GROUP, description, revert);
    }

    public static void pushMemberEdit(String actor, UUID actorId, ChunkGroup group,
                                      Teams.Team sourceTeam, String description, Runnable revert) {
        push(new Entry(actor, group.name, ScopeType.ACTOR_GROUP, description, revert,
                actorId, group, sourceTeam));
    }

    public static void pushGroupEdit(String groupName, String description, Runnable revert) {
        ChunkGroup group = Groups.get(groupName);
        Teams.Team ownerTeam = group == null ? null : Teams.get(group.owner);
        push(new Entry("cmd", groupName, ScopeType.GROUP, description, revert,
                null, group, ownerTeam));
    }

    public static void pushGuard(String groupName, String description, Runnable revert) {
        push("guard", groupName, ScopeType.ADMIN, description, revert);
    }

    /** 队级操作：scope 是队名（删组后组已不存在）。 */
    public static void pushTeam(String actor, String teamName, String description, Runnable revert) {
        push(actor, teamName, ScopeType.TEAM, description, revert);
    }

    private static void push(String actor, String scope, ScopeType scopeType, String description,
                             Runnable revert) {
        push(new Entry(actor, scope, scopeType, description, revert));
    }

    private static void push(Entry entry) {
        STACK.addLast(entry);
        while (STACK.size() > KEEP) {
            STACK.removeFirst();
        }
    }

    /** 弹出最近一条；op=true 时忽略 actor（OP 可撤任意一条）。 */
    public static Entry pop(String actor, boolean op) {
        return pop(actor, null, op);
    }

    public static Entry pop(String actor, UUID actorId, boolean op) {
        if (STACK.isEmpty()) {
            return null;
        }
        if (op) {
            return STACK.removeLast();
        }
        Iterator<Entry> it = STACK.descendingIterator();
        while (it.hasNext()) {
            Entry entry = it.next();
            if (visible(entry, actor, actorId, false)) {
                it.remove();
                return entry;
            }
        }
        return null;
    }

    /** 判断玩家是否属于该撤销条目对应的队伍（优先按 UUID 校验，无 UUID 时回退名称匹配）。 */
    private static boolean ownsScope(Entry entry, String playerName, UUID actorId) {
        Teams.Team team = switch (entry.scopeType()) {
            case NONE, ADMIN -> null;
            case TEAM -> Teams.get(entry.scope());
            case GROUP, ACTOR_GROUP -> {
                ChunkGroup group = Groups.get(entry.scope());
                yield group == null ? null : Teams.get(group.owner);
            }
        };
        if (team == null) {
            return false;
        }
        if (actorId != null) {
            return team.members.contains(actorId);
        }
        return team.memberNames.stream().anyMatch(name -> name.equals(playerName));
    }

    // ---------------------------------------------------------------- 列表 / 指定撤销

    /** 玩家能否看见/撤销这一条：OP 看全部；其他人看"自己做的且仍有权管理"或"本队的"。 */
    private static boolean visible(Entry entry, String actor, UUID actorId, boolean op) {
        if (op) {
            return true;
        }
        if (entry.group() != null) {
            ChunkGroup group = entry.group();
            Teams.Team owner = Teams.get(group.owner);
            Teams.Team source = entry.sourceTeam();
            boolean sameTeam = Groups.get(group.name) == group
                    && owner != null
                    && (source == null || (Teams.get(source.name) == source && source == owner));
            if (!sameTeam) {
                return false;
            }
            if (entry.scopeType() == ScopeType.GROUP) {
                return actorId != null ? owner.members.contains(actorId)
                        : owner.memberNames.stream().anyMatch(name -> name.equals(actor));
            }
            return actorId != null && actorId.equals(entry.actorId())
                    && owner.members.contains(actorId);
        }
        return switch (entry.scopeType()) {
            case ADMIN -> false;
            case NONE -> entry.actor().equals(actor);
            case ACTOR_GROUP -> entry.actor().equals(actor) && ownsScope(entry, actor, actorId);
            case TEAM, GROUP -> ownsScope(entry, actor, actorId);
        };
    }

    /**
     * 撤销栈快照（新的在前），供 {@code /cg undo list}。
     *
     * <p>只返回调用者有权撤销的条目——列表里点得到却撤不了是最糟的体验。
     */
    public static java.util.List<Entry> entries(String actor, boolean op) {
        return entries(actor, null, op);
    }

    public static java.util.List<Entry> entries(String actor, UUID actorId, boolean op) {
        java.util.List<Entry> out = new java.util.ArrayList<>();
        Iterator<Entry> it = STACK.descendingIterator();
        while (it.hasNext()) {
            Entry entry = it.next();
            if (visible(entry, actor, actorId, op)) {
                out.add(entry);
            }
        }
        return out;
    }

    /** 全部条目（面板/诊断用，不做权限过滤）。 */
    public static java.util.List<Entry> entries() {
        java.util.List<Entry> out = new java.util.ArrayList<>();
        Iterator<Entry> it = STACK.descendingIterator();
        while (it.hasNext()) {
            out.add(it.next());
        }
        return out;
    }

    /**
     * 撤销"第 n 条"（1 = 最近），而不是只能撤销最近一条。
     *
     * <p>典型场景：先 fillat 后再 fillat，两次都错了，只想撤前一次——
     * 旧的单条 undo 做不到这件事。
     */
    public static Entry popNth(String actor, boolean op, int n) {
        return popNth(actor, null, op, n);
    }

    public static Entry popNth(String actor, UUID actorId, boolean op, int n) {
        if (n <= 0) {
            return null;
        }
        java.util.List<Entry> snapshot = entries(actor, actorId, op);
        if (n > snapshot.size()) {
            return null;
        }
        Entry target = snapshot.get(n - 1);
        remove(target);
        return target;
    }

    public static void remove(Entry target) {
        Iterator<Entry> it = STACK.iterator();
        while (it.hasNext()) {
            if (it.next() == target) {
                it.remove();
                return;
            }
        }
    }

    /** 组改名后同步更新撤销栈里的 GROUP scope，避免玩家丢失原有撤销权。 */
    public static void rebindGroupScope(String from, String to) {
        if (from == null || to == null || from.equals(to)) {
            return;
        }
        java.util.List<Entry> updated = new java.util.ArrayList<>(STACK.size());
        for (Entry entry : STACK) {
            if ((entry.scopeType() == ScopeType.GROUP || entry.scopeType() == ScopeType.ACTOR_GROUP)
                    && from.equals(entry.scope())) {
                updated.add(new Entry(entry.actor(), to, entry.scopeType(),
                        entry.description(), entry.revert(), entry.actorId(), entry.group(), entry.sourceTeam()));
            } else {
                updated.add(entry);
            }
        }
        STACK.clear();
        STACK.addAll(updated);
    }

    public static int size() {
        return STACK.size();
    }

    public static void clear() {
        STACK.clear();
    }
}