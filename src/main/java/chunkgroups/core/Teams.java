package chunkgroups.core;

import chunkgroups.logic.ChunkGroup;

import chunkgroups.Groups;
import chunkgroups.GroupMod;
import chunkgroups.ext.CostMeter;
import chunkgroups.ext.RandomTickControl;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 队伍与配额：算力预算的归属单位。
 *
 * <p>规则（v1）：
 * <ul>
 *   <li>只有队伍有配额；单人玩家首次使用时自动建一支个人队（名字 {@code @玩家名}）。</li>
 *   <li>每个组属于一支队伍（{@code Group.owner}）；控制台/RCON 建的组归 {@code server}（不受配额约束）。</li>
 *   <li>默认配额 0：新队伍只能暂停/原版，必须由 OP 显式分配。</li>
 * </ul>
 */
public final class Teams {
    /** 控制台/历史组使用的特殊队伍：不限配额。 */
    public static final String SERVER_TEAM = "server";

    /** 额度模式：off=只统计；soft=告警+降速不停机；enforce=当前严格行为。 */
    public enum QuotaMode {
        OFF, SOFT, ENFORCE
    }

    public static QuotaMode quotaMode = QuotaMode.ENFORCE;

    /** 纯原版治理模式：OFF=全功能；THROTTLE=禁超频/锁原版随机刻且允许0/25/50/75/100降速；STRICT=仅允许0/100启停。 */
    public enum VanillaMode {
        OFF, THROTTLE, STRICT
    }

    public static VanillaMode vanillaMode = VanillaMode.OFF;

    public static boolean isVanillaLocked() {
        return vanillaMode != VanillaMode.OFF;
    }

    public static boolean isStrictVanilla() {
        return vanillaMode == VanillaMode.STRICT;
    }

    public static String vanillaModeLabel() {
        return switch (vanillaMode) {
            case OFF -> "off（全功能）";
            case THROTTLE -> "throttle（纯原版·允许0/25/50/75/100降速）";
            case STRICT -> "strict（纯原版·仅0/100启停）";
        };
    }

    public static String validateSpeed(int percent) {
        return switch (vanillaMode) {
            case OFF -> null;
            case THROTTLE -> {
                if (percent > 100) {
                    yield "当前为纯原版限流模式（vanilla=throttle），速度上限为 100%（允许 0/25/50/75/100）";
                }
                if (percent != 0 && percent != 25 && percent != 50 && percent != 75 && percent != 100) {
                    yield "当前为纯原版限流模式（vanilla=throttle），速度仅允许 0 / 25 / 50 / 75 / 100%";
                }
                yield null;
            }
            case STRICT -> (percent == 0 || percent == 100)
                    ? null
                    : "当前为纯原版启停模式（vanilla=strict），速度仅允许 0%（冻结）或 100%（原速）";
        };
    }

    public static int normalizeSpeedForMode(int percent, VanillaMode mode) {
        return switch (mode) {
            case OFF -> percent;
            case STRICT -> percent <= 0 ? 0 : 100;
            case THROTTLE -> {
                if (percent <= 0) {
                    yield 0;
                }
                if (percent >= 100) {
                    yield 100;
                }
                if (percent >= 75) {
                    yield 75;
                }
                if (percent >= 50) {
                    yield 50;
                }
                yield percent >= 25 ? 25 : 0;
            }
        };
    }

    /** 队伍模型。 */
    public static final class Team {
        public final String name;
        public double quotaMs;
        /** 审批后追加的区块上限。 */
        public int extraChunks;
        /** true = 手动设定（不随人数变化）；false = 默认额度/人 × 人数。 */
        public boolean quotaExplicit;
        public final Set<UUID> members = new LinkedHashSet<>();
        /** 成员名（把假人按名字归属到队伍时用）。 */
        public final Set<String> memberNames = new LinkedHashSet<>();
        /** 成员名 -> uuid（离线踢人用）。 */
        public final Map<String, UUID> memberIds = new LinkedHashMap<>();

        public Team(String name) {
            this.name = name;
        }

        public boolean isServer() {
            return SERVER_TEAM.equals(name);
        }

        public boolean hasMember(UUID id) {
            return members.contains(id);
        }
    }

    private static final Map<String, Team> TEAMS = new LinkedHashMap<>();
    /** 待处理的入队邀请：玩家 -> 队伍。 */
    private static final Map<UUID, String> INVITES = new LinkedHashMap<>();
    /** 已落盘处理的申请单幂等键（随 chunkgroups.json 同事务提交，防重启重复发放）。 */
    private static final Set<String> PROCESSED_REQUESTS = new LinkedHashSet<>();

    public static boolean isRequestProcessed(String key) {
        return key != null && PROCESSED_REQUESTS.contains(key);
    }

    public static void markRequestProcessed(String key) {
        if (key == null || key.isEmpty()) {
            return;
        }
        PROCESSED_REQUESTS.add(key);
    }

    public static void unmarkRequestProcessed(String key) {
        if (key != null) {
            PROCESSED_REQUESTS.remove(key);
        }
    }


    /** 运行时配置：总预算、预留、超支判定参数。 */
    public static int serverBudgetMs = 50;
    public static int reserveMs = 20;
    public static double defaultQuotaMs = 0;
    public static int checkIntervalTicks = 100;
    /** 区块体积上限（0 = 不限）。 */
    public static int maxChunksPerGroup = 4096;
    public static int maxChunksPerTeam = 1024;
    public static double overFactor = 1.10;
    public static int overStrikes = 2;
    /** 快速跳闸：每 20 tick（1 秒）看一次，连续 3 次超过 2× 预算就紧急降级。 */
    public static int emergencyIntervalTicks = 20;
    public static double emergencyMsptFactor = 2.0;
    public static int emergencyStrikes = 3;

    private Teams() {
    }

    // ------------------------------------------------------------ 基础查询

    public static Map<String, Team> all() {
        return TEAMS;
    }

    public static Team get(String name) {
        return TEAMS.get(name);
    }

    /** 名称解析：先按原名，再尝试 @名字（个人队）。 */
    public static Team resolve(String name) {
        if (name == null) {
            return null;
        }
        Team team = TEAMS.get(name);
        if (team != null) {
            return team;
        }
        team = TEAMS.get("@" + name);
        if (team != null) {
            return team;
        }
        return name.startsWith("@") ? TEAMS.get(name.substring(1)) : null;
    }

    public static Team serverTeam() {
        Team team = TEAMS.get(SERVER_TEAM);
        if (team == null) {
            team = new Team(SERVER_TEAM);
            team.quotaMs = Integer.MAX_VALUE;
            TEAMS.put(SERVER_TEAM, team);
        }
        return team;
    }

    // ------------------------------------------------------------ 邀请

    /** 邀请某玩家加入队伍；返回 null 表示成功，否则是错误文本。 */
    public static String invite(UUID playerId, String teamName) {
        Team team = TEAMS.get(teamName);
        if (team == null) {
            return "没有这个队伍: " + teamName;
        }
        if (team.isServer()) {
            return "server 队伍不需要邀请";
        }
        if (team.hasMember(playerId)) {
            return "该玩家已经在队伍里";
        }
        INVITES.put(playerId, team.name);
        return null;
    }

    public static String pendingTeam(UUID playerId) {
        return INVITES.get(playerId);
    }

    /** 接受邀请；返回队伍名，失败返回 null。 */
    public static Team accept(UUID playerId, String playerName) {
        String teamName = INVITES.remove(playerId);
        if (teamName == null) {
            return null;
        }
        Team team = TEAMS.get(teamName);
        if (team == null) {
            return null;
        }
        return addMember(team.name, playerId, playerName) ? team : null;
    }

    public static boolean deny(UUID playerId) {
        return INVITES.remove(playerId) != null;
    }

    /** 给队伍发过邀请、还没回应的玩家（uuid -> 名字由调用方补）。 */
    public static java.util.List<UUID> invitesOf(String teamName) {
        java.util.List<UUID> list = new java.util.ArrayList<>();
        for (Map.Entry<UUID, String> e : INVITES.entrySet()) {
            if (e.getValue().equals(teamName)) {
                list.add(e.getKey());
            }
        }
        return list;
    }

    public static Team ensure(String name) {
        return TEAMS.computeIfAbsent(name, Team::new);
    }

    /** 单人的个人队（不存在则创建）。 */
    public static Team personal(UUID memberId, String memberName) {
        String base = "@" + memberName;
        String name = base;
        Team existing = TEAMS.get(name);
        if (existing != null && !existing.members.contains(memberId)) {
            String suffix = memberId.toString().substring(0, 6);
            name = base + "_" + suffix;
            int seq = 2;
            while (TEAMS.containsKey(name) && !TEAMS.get(name).members.contains(memberId)) {
                name = base + "_" + suffix + "_" + seq++;
            }
        }
        Team team = TEAMS.get(name);
        if (team == null) {
            team = new Team(name);
            team.quotaMs = defaultQuotaMs;
            team.members.add(memberId);
            team.memberNames.add(memberName);
            team.memberIds.put(memberName, memberId);
            TEAMS.put(name, team);
            GroupMod.LOG.info("team created: {} (personal)", name);
        } else {
            team.members.add(memberId);
            team.memberNames.add(memberName);
            team.memberIds.put(memberName, memberId);
            recompute(team);
        }
        return team;
    }

    /** 该玩家所属队伍（找不到就建个人队）。 */
    public static Team teamOf(UUID memberId, String memberName) {
        for (Team team : TEAMS.values()) {
            if (team.hasMember(memberId)) {
                return team;
            }
        }
        return personal(memberId, memberName);
    }

    // ------------------------------------------------------------ 管理操作

    public static Team create(String name, double quota) {
        return create(name, quota, false);
    }

    /** explicit=true 表示命令里显式给了额度（0 也算显式，表示"限额 0"）。 */
    public static Team create(String name, double quota, boolean explicit) {
        if (name == null || name.isBlank() || SERVER_TEAM.equals(name) || TEAMS.containsKey(name)) {
            throw new IllegalArgumentException("invalid or duplicate team: " + name);
        }
        Team team = new Team(name);
        team.quotaExplicit = explicit;
        team.quotaMs = Math.max(0, quota);
        TEAMS.put(name, team);
        recompute(team);
        return team;
    }

    public static boolean delete(String name) {
        if (SERVER_TEAM.equals(name)) {
            return false;
        }
        boolean removed = TEAMS.remove(name) != null;
        if (removed) {
            Quotas.clearTeamStrikes(name);
            INVITES.values().removeIf(invitedTeam -> invitedTeam.equals(name));
            reassignOrphans(name, "队伍被删除");
        }
        return removed;
    }

    /**
     * 把"归属已不存在的组"收归 server 队。
     *
     * <p>否则这些组既不计入任何队伍的配额（`usedMs` 按队名匹配）、也不受准入限制，
     * 等于免费 CPU；而且只有 OP 能管理。
     */
    public static int reassignOrphans(String deadTeam, String reason) {
        int n = 0;
        for (ChunkGroup group : Groups.all().values()) {
            if (!deadTeam.equals(group.owner)) {
                continue;
            }
            group.owner = SERVER_TEAM;
            n++;
            chunkgroups.core.Audit.log("system", "组归属收归 server",
                    group.name + "（原因：" + reason + "，原队 " + deadTeam + "）");
            GroupMod.LOG.info("group {} reassigned to server ({}, was {})",
                    group.name, reason, deadTeam);
        }
        if (n > 0) {
            Groups.save();
        }
        return n;
    }

    /** 启动时清理历史遗留的孤儿组（owner 不在队伍表里）。 */
    public static int reconcileOrphans() {
        java.util.Set<String> known = new java.util.HashSet<>(TEAMS.keySet());
        int n = 0;
        for (ChunkGroup group : Groups.all().values()) {
            if (known.contains(group.owner)) {
                continue;
            }
            String old = group.owner;
            group.owner = SERVER_TEAM;
            n++;
            chunkgroups.core.Audit.log("system", "孤儿组收归 server",
                    group.name + "（原队 " + old + " 不存在）");
        }
        if (n > 0) {
            Groups.save();
        }
        return n;
    }

    public static boolean addMember(String teamName, UUID id) {
        return addMember(teamName, id, null);
    }

    public static boolean addMember(String teamName, UUID id, String name) {
        Team team = TEAMS.get(teamName);
        if (team == null || team.isServer()) {
            return false;
        }
        List<String> emptyPersonal = new ArrayList<>();
        for (Team other : TEAMS.values()) {
            if (other != team && removeMembership(other, id)
                    && other.name.startsWith("@") && other.members.isEmpty()) {
                emptyPersonal.add(other.name);
            }
        }
        for (String emptyName : emptyPersonal) {
            TEAMS.remove(emptyName);
            Quotas.clearTeamStrikes(emptyName);
            INVITES.values().removeIf(invitedTeam -> invitedTeam.equals(emptyName));
            reassignOrphans(emptyName, "成员转入其他队伍");
        }
        team.members.add(id);
        if (name != null && !name.isBlank()) {
            team.memberNames.add(name);
            team.memberIds.put(name, id);
        }
        recompute(team);
        return true;
    }

    /** 玩家主动离开所在队伍；个人队（@名字）清空后自动删除。返回离开的队，失败 null。 */
    public static Team leave(UUID playerId) {
        for (Team team : TEAMS.values()) {
            if (team.isServer() || !removeMembership(team, playerId)) {
                continue;
            }
            if (team.name.startsWith("@") && team.members.isEmpty()) {
                TEAMS.remove(team.name);
                Quotas.clearTeamStrikes(team.name);
                INVITES.values().removeIf(invitedTeam -> invitedTeam.equals(team.name));
                reassignOrphans(team.name, "个人队已空");
            }
            return team;
        }
        return null;
    }

    public static boolean removeMember(String teamName, UUID id) {
        Team team = TEAMS.get(teamName);
        if (team == null || !removeMembership(team, id)) {
            return false;
        }
        if (!team.isServer() && team.name.startsWith("@") && team.members.isEmpty()) {
            TEAMS.remove(team.name);
            Quotas.clearTeamStrikes(team.name);
            INVITES.values().removeIf(invitedTeam -> invitedTeam.equals(team.name));
            reassignOrphans(team.name, "成员被移出");
        }
        return true;
    }

    private static boolean removeMembership(Team team, UUID id) {
        boolean removed = team.members.remove(id);
        team.memberIds.entrySet().removeIf(entry -> {
            if (!id.equals(entry.getValue())) {
                return false;
            }
            team.memberNames.remove(entry.getKey());
            return true;
        });
        if (removed) {
            recompute(team);
        }
        return removed;
    }

    /** 队伍当前占用（ms/tick）= 该队所有组的估算成本之和。 */
    /** 有效额度（ms）：server 不限；手动设定优先；否则"每人默认额度 × 人数"。 */
    public static double quotaOf(Team team) {
        if (team == null || team.isServer()) {
            return Integer.MAX_VALUE;
        }
        if (team.quotaExplicit) {
            return team.quotaMs;
        }
        return defaultQuotaMs * Math.max(1, team.members.size());
    }

    /** 重新计算队伍额度（非手动时按人数叠加），写回 quotaMs 供各处展示。 */
    public static void recompute(Team team) {
        if (team == null || team.isServer()) {
            return;
        }
        team.quotaMs = quotaOf(team);
    }

    public static void recomputeAll() {
        for (Team team : TEAMS.values()) {
            recompute(team);
        }
    }

    /** 按名字查队伍里的成员 uuid（离线踢人用；名字来自 memberNames）。 */
    public static java.util.UUID memberIdByName(String teamName, String playerName) {
        Team team = TEAMS.get(teamName);
        if (team == null) {
            return null;
        }
        for (Map.Entry<String, UUID> e : team.memberIds.entrySet()) {
            if (e.getKey().equalsIgnoreCase(playerName)) {
                return e.getValue();
            }
        }
        if (team.members.size() == 1) {
            for (String n : team.memberNames) {
                if (n.equalsIgnoreCase(playerName)) {
                    return team.members.iterator().next();
                }
            }
        }
        return null;
    }

    /** 该队名下所有组的区块总数。 */
    public static int chunkCount(Team team) {
        int n = 0;
        for (ChunkGroup group : groupsOf(team)) {
            n += group.chunkCount();
        }
        return n;
    }

    public static double usedMs(Team team) {
        double sum = 0;
        for (ChunkGroup group : Groups.all().values()) {
            if (team.name.equals(group.owner)) {
                sum += CostService.estimateMs(group);
            }
        }
        return sum;
    }

    public static List<ChunkGroup> groupsOf(Team team) {
        List<ChunkGroup> list = new ArrayList<>();
        for (ChunkGroup group : Groups.all().values()) {
            if (team.name.equals(group.owner)) {
                list.add(group);
            }
        }
        return list;
    }

    // ------------------------------------------------------------ 持久化

    public static JsonArray toJson() {
        JsonArray arr = new JsonArray();
        for (Team team : TEAMS.values()) {
            if (team.isServer()) {
                continue;
            }
            JsonObject o = new JsonObject();
            o.addProperty("name", team.name);
            o.addProperty("quotaMs", team.quotaMs);
            o.addProperty("quotaExplicit", team.quotaExplicit);
            o.addProperty("extraChunks", team.extraChunks);
            JsonObject ids = new JsonObject();
            for (var e : team.memberIds.entrySet()) {
                ids.addProperty(e.getKey(), e.getValue().toString());
            }
            o.add("memberIds", ids);
            JsonArray members = new JsonArray();
            for (UUID id : team.members) {
                members.add(id.toString());
            }
            o.add("members", members);
            JsonArray names = new JsonArray();
            for (String memberName : team.memberNames) {
                names.add(memberName);
            }
            o.add("memberNames", names);
            arr.add(o);
        }
        return arr;
    }

    public static JsonObject configJson() {
        JsonObject o = new JsonObject();
        o.addProperty("serverBudgetMs", serverBudgetMs);
        o.addProperty("reserveMs", reserveMs);
        o.addProperty("defaultQuotaMs", defaultQuotaMs);
        o.addProperty("mode", quotaMode.name());
        o.addProperty("vanillaMode", vanillaMode.name());
        o.addProperty("checkIntervalTicks", checkIntervalTicks);
        o.addProperty("overFactor", overFactor);
        o.addProperty("overStrikes", overStrikes);
        o.addProperty("emergencyIntervalTicks", emergencyIntervalTicks);
        o.addProperty("emergencyMsptFactor", emergencyMsptFactor);
        o.addProperty("emergencyStrikes", emergencyStrikes);
        o.addProperty("maxChunksPerGroup", maxChunksPerGroup);
        o.addProperty("maxChunksPerTeam", maxChunksPerTeam);
        JsonObject random = new JsonObject();
        random.addProperty("mode", RandomTickControl.INSTANCE.mode().name());
        random.addProperty("max", RandomTickControl.INSTANCE.max());
        random.addProperty("charge", RandomTickControl.INSTANCE.charge());
        o.add("randomTicks", random);
        o.addProperty("costReal", CostMeter.INSTANCE.realEnabled());
        JsonObject invites = new JsonObject();
        for (var e : INVITES.entrySet()) {
            invites.addProperty(e.getKey().toString(), e.getValue());
        }
        o.add("invites", invites);
        if (!PROCESSED_REQUESTS.isEmpty()) {
            JsonArray processed = new JsonArray();
            for (String key : PROCESSED_REQUESTS) {
                processed.add(key);
            }
            o.add("processedRequests", processed);
        }

        return o;
    }

    static LoadedSettings prepareLoad(JsonArray arr, JsonObject config) {
        Map<String, Team> teams = new LinkedHashMap<>();
        Map<UUID, String> invites = new LinkedHashMap<>();
        Set<String> processedRequests = new LinkedHashSet<>();
        Team server = new Team(SERVER_TEAM);
        server.quotaMs = Integer.MAX_VALUE;
        teams.put(SERVER_TEAM, server);

        int serverBudgetMs = 50;
        int reserveMs = 20;
        double defaultQuotaMs = 0;
        QuotaMode quotaMode = QuotaMode.ENFORCE;
        VanillaMode vanillaMode = VanillaMode.OFF;
        int checkIntervalTicks = 100;
        double overFactor = 1.10;
        int overStrikes = 2;
        int emergencyIntervalTicks = 20;
        double emergencyMsptFactor = 2.0;
        int emergencyStrikes = 3;
        int maxChunksPerGroup = 4096;
        int maxChunksPerTeam = 1024;
        RandomTickControl.Mode randomMode = RandomTickControl.Mode.FOLLOW_SPEED;
        int randomMax = 5;
        boolean randomCharge = true;
        boolean costReal = false;
        if (config != null) {
            serverBudgetMs = config.has("serverBudgetMs")
                    ? Math.max(0, config.get("serverBudgetMs").getAsInt()) : 50;
            reserveMs = config.has("reserveMs")
                    ? Math.max(0, config.get("reserveMs").getAsInt()) : 20;
            if (config.has("defaultQuotaMs")) {
                double raw = config.get("defaultQuotaMs").getAsDouble();
                defaultQuotaMs = Double.isFinite(raw) ? Math.max(0, Math.min(1000, raw)) : 0;
            }
            if (config.has("mode")) {
                try {
                    quotaMode = QuotaMode.valueOf(
                            config.get("mode").getAsString().toUpperCase(java.util.Locale.ROOT));
                } catch (IllegalArgumentException ignored) {
                    quotaMode = QuotaMode.ENFORCE;
                }
            }
            if (config.has("vanillaMode") && config.get("vanillaMode").isJsonPrimitive()) {
                try {
                    vanillaMode = VanillaMode.valueOf(
                            config.get("vanillaMode").getAsString().toUpperCase(java.util.Locale.ROOT));
                } catch (IllegalArgumentException ignored) {
                    vanillaMode = VanillaMode.OFF;
                }
            }
            checkIntervalTicks = config.has("checkIntervalTicks")
                    ? Math.max(1, config.get("checkIntervalTicks").getAsInt()) : 100;
            if (config.has("overFactor")) {
                double raw = config.get("overFactor").getAsDouble();
                overFactor = Double.isFinite(raw) && raw > 0 ? raw : 1.10;
            }
            overStrikes = config.has("overStrikes")
                    ? Math.max(1, config.get("overStrikes").getAsInt()) : 2;
            emergencyIntervalTicks = config.has("emergencyIntervalTicks")
                    ? Math.max(1, config.get("emergencyIntervalTicks").getAsInt()) : 20;
            if (config.has("emergencyMsptFactor")) {
                double raw = config.get("emergencyMsptFactor").getAsDouble();
                emergencyMsptFactor = Double.isFinite(raw) && raw > 0 ? raw : 2.0;
            }
            emergencyStrikes = config.has("emergencyStrikes")
                    ? Math.max(1, config.get("emergencyStrikes").getAsInt()) : 3;
            maxChunksPerGroup = config.has("maxChunksPerGroup")
                    ? Math.max(0, config.get("maxChunksPerGroup").getAsInt()) : 4096;
            maxChunksPerTeam = config.has("maxChunksPerTeam")
                    ? Math.max(0, config.get("maxChunksPerTeam").getAsInt()) : 1024;
            if (config.has("randomTicks")) {
                JsonObject random = config.getAsJsonObject("randomTicks");
                if (random.has("mode")) {
                    try {
                        randomMode = RandomTickControl.Mode.valueOf(
                                random.get("mode").getAsString().toUpperCase(java.util.Locale.ROOT));
                    } catch (IllegalArgumentException ignored) {
                        randomMode = RandomTickControl.Mode.FOLLOW_SPEED;
                    }
                }
                if (random.has("max")) {
                    randomMax = random.get("max").getAsInt();
                }
                if (random.has("charge")) {
                    randomCharge = random.get("charge").getAsBoolean();
                }
            }
            costReal = config.has("costReal") && config.get("costReal").getAsBoolean();
            if (config.has("invites")) {
                for (var e : config.getAsJsonObject("invites").entrySet()) {
                    try {
                        invites.put(UUID.fromString(e.getKey()), e.getValue().getAsString());
                    } catch (IllegalArgumentException ignored) {
                        // 坏 uuid 忽略
                    }
                }
            }
            if (config.has("processedRequests")) {
                for (var req : config.getAsJsonArray("processedRequests")) {
                    processedRequests.add(req.getAsString());
                }
            }
        }
        for (var element : arr == null ? new JsonArray() : arr) {
            JsonObject o = element.getAsJsonObject();
            String teamName = o.get("name").getAsString();
            if (SERVER_TEAM.equals(teamName)) {
                continue;
            }
            if (teams.containsKey(teamName)) {
                throw new IllegalArgumentException("duplicate team in config: " + teamName);
            }
            Team team = new Team(teamName);
            double rawQuota = o.has("quotaMs") ? o.get("quotaMs").getAsDouble() : defaultQuotaMs;
            team.quotaMs = Double.isFinite(rawQuota) ? Math.max(0, rawQuota) : defaultQuotaMs;
            if (o.has("memberNames")) {
                for (var n : o.getAsJsonArray("memberNames")) {
                    team.memberNames.add(n.getAsString());
                }
            }
            if (o.has("members")) {
                for (var m : o.getAsJsonArray("members")) {
                    try {
                        team.members.add(UUID.fromString(m.getAsString()));
                    } catch (IllegalArgumentException ignored) {
                        // 坏 uuid 忽略
                    }
                }
            }
            team.extraChunks = o.has("extraChunks")
                    ? Math.max(0, o.get("extraChunks").getAsInt()) : 0;
            team.quotaExplicit = o.has("quotaExplicit")
                    ? o.get("quotaExplicit").getAsBoolean() : team.quotaMs > 0;
            if (o.has("memberIds")) {
                for (var e : o.getAsJsonObject("memberIds").entrySet()) {
                    try {
                        team.memberIds.put(e.getKey(), UUID.fromString(e.getValue().getAsString()));
                    } catch (IllegalArgumentException ignored) {
                        // 坏 uuid 忽略
                    }
                }
            }
            if (team.memberIds.isEmpty() && !team.memberNames.isEmpty()
                    && team.memberNames.size() == team.members.size()) {
                var ids = team.members.iterator();
                for (String n : team.memberNames) {
                    if (ids.hasNext()) {
                        team.memberIds.put(n, ids.next());
                    }
                }
            }
            if (!team.quotaExplicit) {
                team.quotaMs = defaultQuotaMs * Math.max(1, team.members.size());
            }
            teams.put(team.name, team);
        }
        invites.values().removeIf(t -> !teams.containsKey(t) || SERVER_TEAM.equals(t));
        return new LoadedSettings(teams, invites, processedRequests, serverBudgetMs, reserveMs,
                defaultQuotaMs, quotaMode, vanillaMode, checkIntervalTicks, overFactor, overStrikes,
                emergencyIntervalTicks, emergencyMsptFactor, emergencyStrikes, maxChunksPerGroup,
                maxChunksPerTeam, randomMode, randomMax, randomCharge, costReal);
    }

    record LoadedSettings(Map<String, Team> teams, Map<UUID, String> invites,
                                  Set<String> processedRequests,
                                  int serverBudgetMs, int reserveMs, double defaultQuotaMs,
                                  QuotaMode quotaMode, VanillaMode vanillaMode,
                                  int checkIntervalTicks, double overFactor,
                                  int overStrikes, int emergencyIntervalTicks, double emergencyMsptFactor,
                                  int emergencyStrikes, int maxChunksPerGroup, int maxChunksPerTeam,
                                  RandomTickControl.Mode randomMode, int randomMax,
                                  boolean randomCharge, boolean costReal) {
        void apply() {
            TEAMS.clear();
            TEAMS.putAll(teams);
            INVITES.clear();
            INVITES.putAll(invites);
            PROCESSED_REQUESTS.clear();
            PROCESSED_REQUESTS.addAll(processedRequests);
            Teams.serverBudgetMs = serverBudgetMs;
            Teams.reserveMs = reserveMs;
            Teams.defaultQuotaMs = defaultQuotaMs;
            Teams.quotaMode = quotaMode;
            Teams.vanillaMode = vanillaMode;
            Teams.checkIntervalTicks = checkIntervalTicks;
            Teams.overFactor = overFactor;
            Teams.overStrikes = overStrikes;
            Teams.emergencyIntervalTicks = emergencyIntervalTicks;
            Teams.emergencyMsptFactor = emergencyMsptFactor;
            Teams.emergencyStrikes = emergencyStrikes;
            Teams.maxChunksPerGroup = maxChunksPerGroup;
            Teams.maxChunksPerTeam = maxChunksPerTeam;
            RandomTickControl.INSTANCE.setMode(vanillaMode != VanillaMode.OFF
                    ? RandomTickControl.Mode.VANILLA_PARITY : randomMode);
            RandomTickControl.INSTANCE.setMax(randomMax);
            RandomTickControl.INSTANCE.setCharge(randomCharge);
            CostMeter.INSTANCE.setRealEnabled(costReal);
        }
    }
}
