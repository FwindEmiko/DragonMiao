package top.miragedge.dragonmiao.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * 消息工具 - MiniMessage 渲染 + Floodgate 软依赖检测
 * <p>
 * 通过反射调用 FloodgateApi, 避免硬依赖 (Floodgate 缺失时所有玩家按 Java 版处理)。
 */
public final class MessageUtil {

    private static final MiniMessage MINI = MiniMessage.miniMessage();

    private static boolean floodgateAvailable = false;
    private static Object floodgateInstance;
    private static Method isFloodgatePlayerMethod;
    private static Logger logger;

    private MessageUtil() {}

    /**
     * 初始化 Floodgate 检测。在插件 onEnable 调用一次。
     */
    public static void init(Logger pluginLogger) {
        logger = pluginLogger;
        try {
            Class<?> apiClass = Class.forName("org.geysermc.floodgate.api.FloodgateApi");
            Method getInstance = apiClass.getMethod("getInstance");
            floodgateInstance = getInstance.invoke(null);
            isFloodgatePlayerMethod = apiClass.getMethod("isFloodgatePlayer", UUID.class);
            floodgateAvailable = true;
            logger.info("DragonMiao: Floodgate 已检测到, 将按玩家类型分发消息。");
        } catch (ClassNotFoundException e) {
            floodgateAvailable = false;
            logger.info("DragonMiao: 未检测到 Floodgate, 所有玩家按 Java 版处理。");
        } catch (Exception e) {
            floodgateAvailable = false;
            logger.warning("DragonMiao: Floodgate 检测失败: " + e.getMessage());
        }
    }

    /**
     * 判断玩家是否为基岩版 (Floodgate)。
     */
    public static boolean isBedrockPlayer(Player player) {
        if (!floodgateAvailable || player == null) return false;
        try {
            Object result = isFloodgatePlayerMethod.invoke(floodgateInstance, player.getUniqueId());
            return Boolean.TRUE.equals(result);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 根据玩家类型返回合适的消息组件。
     * Java: MiniMessage 渲染 (支持 gradient 等高级标签)
     * Bedrock: 纯文本 (BE 端 § 码已在配置里写好, 直接 plain text 即可保留 § 码)
     */
    public static Component resolve(Player player, String jeTemplate, String beTemplate) {
        if (isBedrockPlayer(player)) {
            // Bedrock 直接传 § 码字符串, 不做 MiniMessage 解析
            return Component.text().content(beTemplate).build();
        }
        return MINI.deserialize(jeTemplate);
    }

    /**
     * 渲染 MiniMessage 字符串为 Component (仅 Java 版语义)。
     */
    public static Component mini(String miniMessage) {
        return MINI.deserialize(miniMessage);
    }

    /**
     * 应用占位符替换。
     */
    public static String apply(String template, String... kvPairs) {
        String result = template;
        for (int i = 0; i + 1 < kvPairs.length; i += 2) {
            result = result.replace(kvPairs[i], kvPairs[i + 1]);
        }
        return result;
    }
}
