package top.miragedge.dragonmiao.util;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.Player;

/**
 * 音效播放工具
 */
public final class SoundUtil {

    private SoundUtil() {}

    /**
     * 全服每位在线玩家各自播放音效 (不依赖世界位置)
     */
    public static void playGlobalSound(Sound sound, float volume, float pitch) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.playSound(player.getLocation(), sound, volume, pitch);
        }
    }

    /**
     * 在指定位置播放音效 (仅附近玩家可感知)
     */
    public static void playLocalSound(Location location, Sound sound, float volume, float pitch) {
        if (location == null || location.getWorld() == null) return;
        location.getWorld().playSound(location, sound, volume, pitch);
    }

    /**
     * 安全解析音效名, 失败时返回 null
     */
    public static Sound parseSound(String name) {
        if (name == null || name.isBlank()) return null;
        try {
            return Sound.valueOf(name.toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
