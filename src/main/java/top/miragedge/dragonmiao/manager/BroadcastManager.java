package top.miragedge.dragonmiao.manager;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import top.miragedge.dragonmiao.config.DragonMiaoConfig;
import top.miragedge.dragonmiao.model.DragonRecord;
import top.miragedge.dragonmiao.util.MessageUtil;
import top.miragedge.dragonmiao.util.SoundUtil;
import top.miragedge.dragonmiao.util.TimeUtil;

/**
 * 消息广播管理 - JE/BE 双模板分发 + 全服音效。
 * <p>
 * 每条广播都会:
 * <ol>
 *   <li>替换占位符</li>
 *   <li>按玩家类型 (Java/Bedrock) 选择对应模板渲染</li>
 *   <li>仅发送给持有 dragonmiao.notify 权限的玩家</li>
 *   <li>每位接收者本地播放音效</li>
 * </ol>
 */
public final class BroadcastManager {

    private final DragonMiaoConfig config;

    public BroadcastManager(DragonMiaoConfig config) {
        this.config = config;
    }

    /**
     * 龙复活广播。
     */
    public void broadcastRespawn(DragonRecord record) {
        String dragonIndex = String.valueOf(record.getGlobalIndex());
        String jeTpl = MessageUtil.apply(config.getRespawnMsgJe(),
                "%dragon_index%", dragonIndex);
        String beTpl = MessageUtil.apply(config.getRespawnMsgBe(),
                "%dragon_index%", dragonIndex);

        Sound sound = config.getRespawnSound();
        float vol = config.getRespawnSoundVolume();
        float pitch = config.getRespawnSoundPitch();

        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.hasPermission("dragonmiao.notify")) continue;
            Component msg = MessageUtil.resolve(player, jeTpl, beTpl);
            player.sendMessage(msg);
            if (sound != null) {
                player.playSound(player.getLocation(), sound, vol, pitch);
            }
        }
    }

    /**
     * 龙击杀广播 (普通情况)。
     */
    public void broadcastKill(DragonRecord record) {
        String dragonIndex = String.valueOf(record.getGlobalIndex());
        String killer = record.getKillerName() != null ? record.getKillerName() : "???";
        String duration = TimeUtil.formatDuration(record.getDurationSeconds());

        String jeTpl = MessageUtil.apply(config.getKillMsgJe(),
                "%killer%", killer,
                "%dragon_index%", dragonIndex,
                "%duration%", duration);
        String beTpl = MessageUtil.apply(config.getKillMsgBe(),
                "%killer%", killer,
                "%dragon_index%", dragonIndex,
                "%duration%", duration);

        Sound sound = config.getKillSound();
        float vol = config.getKillSoundVolume();
        float pitch = config.getKillSoundPitch();

        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.hasPermission("dragonmiao.notify")) continue;
            Component msg = MessageUtil.resolve(player, jeTpl, beTpl);
            player.sendMessage(msg);
            if (sound != null) {
                player.playSound(player.getLocation(), sound, vol, pitch);
            }
        }
    }

    /**
     * 首龙诞生广播 (替代普通 kill 广播)。
     *
     * @param record          击杀记录
     * @param firstPlayerName 首个进入末地玩家名 (来自 DragonTracker)
     */
    public void broadcastFirstDragon(DragonRecord record, String firstPlayerName) {
        String dragonIndex = String.valueOf(record.getGlobalIndex());
        String killer = record.getKillerName() != null ? record.getKillerName() : "???";
        String duration = TimeUtil.formatDuration(record.getDurationSeconds());
        String firstName = firstPlayerName != null ? firstPlayerName : "???";

        String jeTpl = MessageUtil.apply(config.getFirstDragonMsgJe(),
                "%killer%", killer,
                "%dragon_index%", dragonIndex,
                "%duration%", duration,
                "%first_player%", firstName);
        String beTpl = MessageUtil.apply(config.getFirstDragonMsgBe(),
                "%killer%", killer,
                "%dragon_index%", dragonIndex,
                "%duration%", duration,
                "%first_player%", firstName);

        Sound sound = config.getKillSound();
        float vol = config.getKillSoundVolume();
        float pitch = config.getKillSoundPitch();

        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.hasPermission("dragonmiao.notify")) continue;
            Component msg = MessageUtil.resolve(player, jeTpl, beTpl);
            player.sendMessage(msg);
            if (sound != null) {
                player.playSound(player.getLocation(), sound, vol, pitch);
            }
        }
    }

    /**
     * 龙蛋掉落本地广播 (在掉落点附近, 不全服)。
     */
    public void broadcastEggDropLocal(Location location) {
        if (location == null || location.getWorld() == null) return;

        String jeTpl = config.getEggDropMsgJe();
        String beTpl = config.getEggDropMsgBe();
        Sound sound = config.getEggDropSound();
        float vol = config.getEggDropSoundVolume();
        float pitch = config.getEggDropSoundPitch();

        // 在掉落点附近 64 格范围内的玩家收到提示
        double radius = 64.0;
        for (Player player : location.getWorld().getPlayers()) {
            if (player.getLocation().distanceSquared(location) > radius * radius) continue;
            Component msg = MessageUtil.resolve(player, jeTpl, beTpl);
            player.sendMessage(msg);
        }
        if (sound != null) {
            SoundUtil.playLocalSound(location, sound, vol, pitch);
        }
    }
}
