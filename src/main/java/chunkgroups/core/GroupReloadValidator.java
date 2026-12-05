package chunkgroups.core;

import chunkgroups.logic.ChunkCoordinate;
import chunkgroups.logic.ChunkCoordinates;
import chunkgroups.logic.ChunkGroup;
import chunkgroups.logic.GroupMode;

import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * reload 的纯逻辑预检：在替换 {@code GroupStore} 之前验证所有 fault 组仍然存在、
 * GroupKey/身份未变、成员集合与首次 fault 快照完全一致、状态保持 UNLOADED。
 *
 * <p>这个类不碰 Minecraft 世界，也不改任何对象；Groups.reload 只有在 {@link #validate}
 * 通过后才允许 applyParsed。这样 T47 可以在不启动服务端的情况下验证“整次拒绝”。
 */
public final class GroupReloadValidator {
    public enum Rejection {
        NONE,
        FAULTED_GROUP_MISSING,
        FAULTED_GROUP_IDENTITY_CHANGED,
        FAULTED_GROUP_KEY_CHANGED,
        FAULTED_GROUP_STATE_CHANGED,
        GROUP_MEMBERSHIP_CHANGED,
        DUPLICATE_CHUNK_OWNERSHIP
    }

    public record Validation(boolean accepted, Rejection rejection, FaultRecord fault) {
        public Validation {
            Objects.requireNonNull(rejection, "rejection");
        }

        public static Validation ok() {
            return new Validation(true, Rejection.NONE, null);
        }

        public static Validation rejected(Rejection rejection, FaultRecord fault) {
            return new Validation(false, rejection, fault);
        }

        public String code() {
            return rejection.name();
        }
    }

    private GroupReloadValidator() {
    }

    public static Validation validate(Map<String, ChunkGroup> current,
                                      Map<String, ChunkGroup> incoming,
                                      GroupIdentityRegistry identities,
                                      AccountingFaultRegistry faults) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(incoming, "incoming");
        Objects.requireNonNull(identities, "identities");
        Objects.requireNonNull(faults, "faults");

        for (FaultRecord fault : faults.snapshot().values()) {
            GroupKey key = fault.groupKey();
            String name = key.canonicalName();
            ChunkGroup currentGroup = current.get(name);
            ChunkGroup incomingGroup = incoming.get(name);

            if (currentGroup == null || incomingGroup == null) {
                return Validation.rejected(Rejection.FAULTED_GROUP_MISSING, fault);
            }
            if (!key.equals(GroupKey.of(currentGroup, name))
                    || !key.equals(GroupKey.of(incomingGroup, name))) {
                return Validation.rejected(Rejection.FAULTED_GROUP_KEY_CHANGED, fault);
            }
            if (!Objects.equals(fault.groupRuntimeId(), identities.idOf(currentGroup))) {
                return Validation.rejected(Rejection.FAULTED_GROUP_IDENTITY_CHANGED, fault);
            }
            GroupRuntimeId incomingId = identities.idOf(incomingGroup);
            if (incomingId != null && !Objects.equals(fault.groupRuntimeId(), incomingId)) {
                // bindLoaded 前新对象通常还没有 ID；若已经绑定却不同，直接拒绝。
                return Validation.rejected(Rejection.FAULTED_GROUP_IDENTITY_CHANGED, fault);
            }
            if (currentGroup.state != GroupMode.UNLOADED
                    || incomingGroup.state != GroupMode.UNLOADED) {
                return Validation.rejected(Rejection.FAULTED_GROUP_STATE_CHANGED, fault);
            }
            Set<Long> currentMembers = memberKeys(currentGroup);
            Set<Long> incomingMembers = memberKeys(incomingGroup);
            if (!currentMembers.equals(fault.affectedChunkKeys())
                    || !incomingMembers.equals(fault.affectedChunkKeys())) {
                return Validation.rejected(Rejection.GROUP_MEMBERSHIP_CHANGED, fault);
            }
        }
        java.util.Map<String, java.util.Map<Long, String>> seen = new java.util.HashMap<>();
        for (ChunkGroup group : incoming.values()) {
            java.util.Map<Long, String> byDim = seen.computeIfAbsent(
                    group.dimension, ignored -> new java.util.HashMap<>());
            for (ChunkCoordinate chunk : group.chunks()) {
                long key = ChunkCoordinates.pack(chunk.x(), chunk.z());
                String first = byDim.putIfAbsent(key, group.name);
                if (first != null) {
                    chunkgroups.GroupMod.LOG.warn(
                            "reload rejected: duplicate chunk [{},{}] in {} owned by {} and {}",
                            chunk.x(), chunk.z(), group.dimension, first, group.name);
                    return Validation.rejected(Rejection.DUPLICATE_CHUNK_OWNERSHIP, null);
                }
            }
        }
        return Validation.ok();
    }

    /** 完整成员集合，按 ChunkPos.asLong 去重；不是 owner/已加载子集。 */
    public static Set<Long> memberKeys(ChunkGroup group) {
        Objects.requireNonNull(group, "group");
        Set<Long> keys = new HashSet<>();
        for (ChunkCoordinate chunk : group.chunks()) {
            keys.add(ChunkCoordinates.pack(chunk.x(), chunk.z()));
        }
        return Set.copyOf(keys);
    }
}
