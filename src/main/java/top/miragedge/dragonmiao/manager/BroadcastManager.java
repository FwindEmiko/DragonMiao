package top.miragedge.dragonmiao.manager;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import top.miragedge.dragonmiao.config.DragonMiaoConfig;
import top.miragedge.dragonmiao.model.DragonRecord;

/**
 * 消息广播管理 (精简版)。
 * <p>
 * 统一使用 MiniMessage 渲染 (Geyser/Floodgate 会自动 fallback 不支持的标签),
 * 不再维护 BE 单独模板。仅保留击杀广播。
 */
public final class BroadcastManager {

    private static final MiniMessage MINI = MiniMessage.miniMessage();

    private final DragonMiaoConfig config;

    public BroadcastManager(DragonMiaoConfig config) {
        this.config = config;
    }

    /**
     * 龙击杀广播。替换占位符后发送给持有 dragonmiao.notify 权限的在线玩家, 并播放音效。
     */
    public void broadcastKill(DragonRecord record) {
        String dragonIndex = String.valueOf(record.getGlobalIndex());
        String killer = record.getKillerName() != null ? record.getKillerName() : "???";

        // 击杀者名转义 MiniMessage 特殊字符 (基岩端玩家名可含标签语法, 防全服注入)
        String tpl = config.getKillMsg()
                .replace("%killer%", escapeMini(killer))
                .replace("%dragon_index%", dragonIndex);
        Component msg = MINI.deserialize(tpl);

        Sound sound = config.getKillSound();
        float vol = config.getKillSoundVolume();
        float pitch = config.getKillSoundPitch();

        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.hasPermission("dragonmiao.notify")) continue;
            player.sendMessage(msg);
            if (sound != null) {
                player.playSound(player.getLocation(), sound, vol, pitch);
            }
        }
    }

    /** 转义 MiniMessage 特殊字符, 防止击杀者名被解析为格式标签。 */
    private static String escapeMini(String input) {
        if (input == null) return "";
        return input.replace("\\", "\\\\")
                .replace("<", "\\<")
                .replace(">", "\\>");
    }

}