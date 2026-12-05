package chunkgroups.mixin;

import chunkgroups.ext.Metrics;
import chunkgroups.ext.mixin.ScheduledCostMixin;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F04 / CG-04 的 Mixin 契约测试。
 *
 * <p>只验证配置与类形态：两个配置被 fabric.mod.json 加载、required 生效、
 * {@code ScheduledCostMixin} 不再包含 drain 计时、唯一计时入口仍在。
 * 这**不是**运行时注入验证；运行时注入由真实服务端启动单独验证。
 */
class MixinConfigContractTest {

    @Test
    @DisplayName("配置：两个 mixin JSON 都被 fabric.mod.json 加载且 required")
    void mixinConfigsAreRegistered() {
        JsonObject mod = resource("/fabric.mod.json");
        JsonArray mixins = mod.getAsJsonArray("mixins");
        Set<String> loaded = strings(mixins);
        assertTrue(loaded.contains("chunkgroups.mixins.json"), "缺少主 mixin 配置");
        assertTrue(loaded.contains("chunkgroups-ext.mixins.json"), "缺少 ext mixin 配置");

        JsonObject main = resource("/chunkgroups.mixins.json");
        assertTrue(main.get("required").getAsBoolean(), "主配置必须 required");
        assertTrue(strings(main.getAsJsonArray("server")).contains("CostLevelTicksMixin"),
                "CostLevelTicksMixin 未注册");

        JsonObject ext = resource("/chunkgroups-ext.mixins.json");
        assertTrue(ext.get("required").getAsBoolean(), "ext 配置必须 required");
        assertTrue(strings(ext.getAsJsonArray("server")).contains("ScheduledCostMixin"),
                "ScheduledCostMixin 未注册");
    }

    @Test
    @DisplayName("ScheduledCostMixin：只剩容器索引，不再有 drain 计时")
    void scheduledMixinOnlyIndexesContainers() {
        Set<String> methods = methodNames(ScheduledCostMixin.class);
        assertTrue(methods.contains("chunkgroups$addContainer"), "容器登记入口丢失");
        assertTrue(methods.contains("chunkgroups$removeContainer"), "容器移除入口丢失");
        assertFalse(methods.stream().anyMatch(name -> name.contains("drain")),
                "ScheduledCostMixin 仍残留 drain 计时方法：" + methods);
    }

    @Test
    @DisplayName("CostLevelTicksMixin：唯一计时入口仍在")
    void costLevelTicksMixinStillWrapsConsumer() {
        Method method = assertDoesNotThrow(() -> CostLevelTicksMixin.class
                .getDeclaredMethod("chunkgroups$timeEachTick", BiConsumer.class));
        assertEquals(BiConsumer.class, method.getReturnType());
    }

    @Test
    @DisplayName("Metrics：scheduledDrains 计数器已删除")
    void scheduledDrainsCounterIsGone() {
        assertThrows(NoSuchFieldException.class,
                () -> Metrics.class.getDeclaredField("scheduledDrains"));
    }

    private static Set<String> methodNames(Class<?> type) {
        Set<String> names = new HashSet<>();
        for (Method method : type.getDeclaredMethods()) {
            names.add(method.getName());
        }
        return names;
    }

    private static Set<String> strings(JsonArray array) {
        Set<String> values = new HashSet<>();
        for (JsonElement element : array) {
            values.add(element.getAsString());
        }
        return values;
    }

    private static JsonObject resource(String name) {
        try (InputStream in = MixinConfigContractTest.class.getResourceAsStream(name)) {
            assertNotNull(in, "找不到资源：" + name);
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .getAsJsonObject();
        } catch (IOException e) {
            throw new AssertionError("读取资源失败：" + name, e);
        }
    }
}
