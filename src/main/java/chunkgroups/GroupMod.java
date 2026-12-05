package chunkgroups;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class GroupMod implements ModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("chunkgroups");

    @Override
    public void onInitialize() {
        // 版本串从元数据取，避免每次换 MC 版本都手改（1.21.11 移植时踩过一次）
        String version = FabricLoader.getInstance().getModContainer("chunkgroups")
                .map(c -> c.getMetadata().getVersion().getFriendlyString())
                .orElse("unknown");
        LOG.info("ChunkGovernor {} initialised", version);
    }
}
