package top.miragedge.dragonmiao.manager;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import top.miragedge.dragonmiao.config.DragonMiaoConfig;
import top.miragedge.dragonmiao.model.DragonRecord;
import top.miragedge.dragonmiao.util.SoundUtil;

/**
 * 消息广播管理 (精简版)。
 * <p>
 * 统一使用 MiniMessage 渲染 (Geyser/Floodgate 会自动 fallback 不支持的标签),
 * 不再维护 BE 单独模板。仅保留击杀广播与龙蛋掉落本地提示。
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

        String tpl = config.getKillMsg()
                .replace("%killer%", killer)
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

    /**
     * 龙蛋掉落本地提示 (在掉落点附近, 不全服)。
     */
    public void broadcastEggDropLocal(Location location) {
        if (location == null || location.getWorld() == null) return;

        String tpl = config.getEggDropMsg();
        Component msg = MINI.deserialize(tpl);
        Sound sound = config.getEggDropSound();
        float vol = config.getEggDropSoundVolume();
        float pitch = config.getEggDropSoundPitch();

        // 在掉落点附近 64 格范围内的玩家收到提示
        double radius = 64.0;
        for (Player player : location.getWorld().getPlayers()) {
            if (player.getLocation().distanceSquared(location) > radius * radius) continue;
            player.sendMessage(msg);
        }
        if (sound != null) {
            SoundUtil.playLocalSound(location, sound, vol, pitch);
        }
    }
}
