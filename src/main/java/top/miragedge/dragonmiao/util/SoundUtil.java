package top.miragedge.dragonmiao.util;

import org.bukkit.Sound;

/**
 * 音效播放工具
 */
public final class SoundUtil {

    private SoundUtil() {}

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