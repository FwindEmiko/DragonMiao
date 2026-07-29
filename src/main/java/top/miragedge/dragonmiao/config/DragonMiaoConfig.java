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

    public int getEggDropAmount() {
        return Math.max(1, config.getInt("egg.drop-amount", 1));
    }

    public int getSpecialEggCount() {
        return Math.max(0, config.getInt("egg.special-egg-count", 10));
    }

    public String getEggNameJe() {
        return config.getString("egg.special-egg-name.je",
                "<gradient:#c084fc:#a855f7><bold>✦ 星辉龙蛋 ✦</bold></gradient>");
    }

    public String getEggNameBe() {
        return config.getString("egg.special-egg-name.be", "§5§l✦ 星辉龙蛋 ✦");
    }

    public double getDropOffsetX() { return config.getDouble("egg.drop-offset.x", 0.0); }
    public double getDropOffsetY() { return config.getDouble("egg.drop-offset.y", 1.0); }
    public double getDropOffsetZ() { return config.getDouble("egg.drop-offset.z", 0.0); }

    // === Messages ===

    public String getRespawnMsgJe() {
        return config.getString("messages.respawn.je",
                "<gradient:#c084fc:#a855f7><bold>✦ 第 %dragon_index% 只末影龙正在苏醒...</bold></gradient>");
    }

    public String getRespawnMsgBe() {
        return config.getString("messages.respawn.be", "§5§l✦ 第 %dragon_index% 只末影龙正在苏醒...");
    }

    public String getKillMsgJe() {
        return config.getString("messages.kill.je",
                "<gradient:#c084fc:#a855f7><bold>✦ %killer%</bold> <white>击杀了服务器的</white> "
                        + "<bold>第 %dragon_index% 只</bold> <white>末影龙</white></gradient>\n"
                        + "<dark_purple>└ 存活时间: <gold>%duration%</gold></dark_purple>");
    }

    public String getKillMsgBe() {
        return config.getString("messages.kill.be",
                "§5✦ §f%killer% §5击杀了服务器的第 %dragon_index% 只末影龙\n§5└ 存活时间: §e%duration%");
    }

    public String getFirstDragonMsgJe() {
        return config.getString("messages.first-dragon.je",
                "<gradient:#c084fc:#a855f7><bold>✦ 首龙诞生！</bold> <white>自从</white> "
                        + "<aqua>%first_player%</aqua> <white>踏入末地已过去</white> <gold>%duration%</gold></gradient>");
    }

    public String getFirstDragonMsgBe() {
        return config.getString("messages.first-dragon.be",
                "§5✦ 首龙诞生！§7自从§b%first_player%§7踏入末地已过去§e%duration%");
    }

    public String getEggDropMsgJe() {
        return config.getString("messages.egg-drop.je",
                "<light_purple>✦ 一枚星辉龙蛋降临在末地传送门之上</light_purple>");
    }

    public String getEggDropMsgBe() {
        return config.getString("messages.egg-drop.be", "§d✦ 一枚星辉龙蛋降临在末地传送门之上");
    }

    // === Sounds ===

    public Sound getRespawnSound() {
        return SoundUtil.parseSound(config.getString("sounds.respawn.sound",
                "ENTITY_ENDER_DRAGON_GROWL"));
    }

    public float getRespawnSoundVolume() {
        return (float) config.getDouble("sounds.respawn.volume", 1.0);
    }

    public float getRespawnSoundPitch() {
        return (float) config.getDouble("sounds.respawn.pitch", 0.8);
    }

    public Sound getKillSound() {
        return SoundUtil.parseSound(config.getString("sounds.kill.sound",
                "ENTITY_ENDER_DRAGON_DEATH"));
    }

    public float getKillSoundVolume() {
        return (float) config.getDouble("sounds.kill.volume", 1.0);
    }

    public float getKillSoundPitch() {
        return (float) config.getDouble("sounds.kill.pitch", 1.0);
    }

    public Sound getEggDropSound() {
        return SoundUtil.parseSound(config.getString("sounds.egg-drop.sound",
                "ENTITY_ITEM_PICKUP"));
    }

    public float getEggDropSoundVolume() {
        return (float) config.getDouble("sounds.egg-drop.volume", 0.5);
    }

    public float getEggDropSoundPitch() {
        return (float) config.getDouble("sounds.egg-drop.pitch", 1.5);
    }

    public Sound getReloadSound() {
        return SoundUtil.parseSound(config.getString("sounds.reload.sound",
                "BLOCK_NOTE_BLOCK_PLING"));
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

    public boolean isFirstDragonFallbackEnabled() {
        return config.getBoolean("storage.first-dragon-fallback", true);
    }
}
