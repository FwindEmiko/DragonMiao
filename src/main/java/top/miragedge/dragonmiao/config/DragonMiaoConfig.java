package top.miragedge.dragonmiao.config;

import org.bukkit.Sound;
import org.bukkit.configuration.file.FileConfiguration;
import top.miragedge.dragonmiao.util.SoundUtil;

/**
 * 配置访问门面 - 包装 FileConfiguration 提供类型安全访问。
 * 所有 getter 自带默认值, 配置缺失不会抛异常。
 */
public final class DragonMiaoConfig {

    private FileConfiguration config;

    public DragonMiaoConfig(FileConfiguration config) {
        this.config = config;
    }

    /**
     * 重载后刷新内部 FileConfiguration 引用 (reloadConfig 会替换 FileConfiguration 对象)。
     */
    public void refresh(FileConfiguration newConfig) {
        this.config = newConfig;
    }

    public boolean isEnabled() {
        return config.getBoolean("enabled", true);
    }

    public boolean isDebug() {
        return config.getBoolean("debug", false);
    }

    // === Egg ===

    public int getSpecialEggCount() {
        return Math.max(0, config.getInt("egg.special-egg-count", 10));
    }

    public String getEggNameJe() {
        return config.getString("egg.special-egg-name",
                "<gradient:#c084fc:#a855f7><bold>龙蛋</bold></gradient>");
    }

    // === Messages ===

    public String getKillMsg() {
        return config.getString("messages.kill",
                "<gradient:#c084fc:#a855f7><bold>✦ %killer%</bold> <white>击杀了服务器的</white> "
                        + "<bold>第 %dragon_index% 只</bold> <white>末影龙</white></gradient>");
    }

    public String getEggDropMsg() {
        return config.getString("messages.egg-drop",
                "<light_purple>✦ 一枚龙蛋降临在末地传送门之上</light_purple>");
    }

    // === Sounds ===

    public Sound getKillSound() {
        return SoundUtil.parseSound(config.getString("sounds.kill", "ENTITY_ENDER_DRAGON_DEATH"));
    }

    public float getKillSoundVolume() {
        return (float) config.getDouble("sounds.kill.volume", 1.0);
    }

    public float getKillSoundPitch() {
        return (float) config.getDouble("sounds.kill.pitch", 1.0);
    }

    public Sound getEggDropSound() {
        return SoundUtil.parseSound(config.getString("sounds.egg-drop", "ENTITY_ITEM_PICKUP"));
    }

    public float getEggDropSoundVolume() {
        return (float) config.getDouble("sounds.egg-drop.volume", 0.5);
    }

    public float getEggDropSoundPitch() {
        return (float) config.getDouble("sounds.egg-drop.pitch", 1.5);
    }

    public Sound getReloadSound() {
        return SoundUtil.parseSound(config.getString("sounds.reload", "BLOCK_NOTE_BLOCK_PLING"));
    }

    public float getReloadSoundVolume() {
        return (float) config.getDouble("sounds.reload.volume", 1.0);
    }

    public float getReloadSoundPitch() {
        return (float) config.getDouble("sounds.reload.pitch", 2.0);
    }

    // === Storage ===

    public String getStorageFile() {
        return config.getString("storage.file", "data.yml");
    }
}
