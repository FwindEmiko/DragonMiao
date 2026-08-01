package top.miragedge.dragonmiao.data;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import top.miragedge.dragonmiao.model.DragonRecord;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 数据持久化层 - 基于 YAML 的同步读 / 同步写。
 * <p>
 * 线程安全: FileConfiguration 非线程安全, 所有读写均在主线程同步执行。
 * data.yml 通常仅几 KB, 同步 IO 耗时 &lt; 10ms, 可接受。
 * 批量模式 (beginBatch/commitBatch) 合并多次 setter 为一次保存。
 * <p>
 * 精简数据模型 (仅全服统计):
 * <ul>
 *   <li>global-dragon-counter: 全服累计击杀龙数</li>
 *   <li>global-egg-counter: 全服累计产出蛋数</li>
 *   <li>records: 按 world 分组的击杀记录 (供命令查询)</li>
 * </ul>
 */
public final class DragonDataStore {

    private final Logger logger;
    private final File dataFile;
    private FileConfiguration data;
    private boolean dirty = false;
    private boolean batching = false;

    public DragonDataStore(Plugin plugin, String fileName) {
        this.logger = plugin.getLogger();
        this.dataFile = new File(plugin.getDataFolder(), fileName);
    }

    /**
     * 加载 (或创建) data.yml。在 onEnable 主线程同步调用。
     */
    public void load() {
        if (!dataFile.exists()) {
            dataFile.getParentFile().mkdirs();
            try {
                if (!dataFile.createNewFile()) {
                    logger.warning("DragonMiao: data.yml 已存在, 跳过创建。");
                }
            } catch (IOException e) {
                logger.log(Level.SEVERE, "DragonMiao: 无法创建 data.yml", e);
            }
        }
        data = YamlConfiguration.loadConfiguration(dataFile);
        data.addDefault("global-egg-counter", 0);
        data.addDefault("global-dragon-counter", 0);
        data.options().copyDefaults(true);
        logger.info("DragonMiao: data.yml 已加载。"
                + " 全局龙数=" + getGlobalDragonCounter()
                + " 全局蛋数=" + getGlobalEggCounter());
    }

    /**
     * 进入批量更新模式。期间 setter 仅标记 dirty, 不立即保存。
     * 必须配对调用 {@link #commitBatch}, 建议 try-finally 包裹。
     */
    public void beginBatch() {
        batching = true;
    }

    /**
     * 提交批量更新, 触发一次同步保存。
     */
    public void commitBatch() {
        batching = false;
        if (dirty) {
            save();
        }
    }

    /**
     * 同步保存到磁盘 (主线程调用)。
     */
    public void save() {
        if (!dirty) return;
        try {
            data.save(dataFile);
            dirty = false;
        } catch (IOException e) {
            logger.log(Level.SEVERE, "DragonMiao: data.yml 保存失败", e);
        }
    }

    /**
     * 标记数据已修改。非批量模式下立即同步保存。
     */
    private void markDirty() {
        dirty = true;
        if (!batching) {
            save();
        }
    }

    // ===== Global counters =====

    public int getGlobalEggCounter() {
        return data.getInt("global-egg-counter", 0);
    }

    public void setGlobalEggCounter(int value) {
        data.set("global-egg-counter", value);
        markDirty();
    }

    public int getGlobalDragonCounter() {
        return data.getInt("global-dragon-counter", 0);
    }

    public void setGlobalDragonCounter(int value) {
        data.set("global-dragon-counter", value);
        markDirty();
    }

    // ===== Records =====

    /**
     * 读取指定世界所有历史记录 (按写入顺序)。
     */
    public List<DragonRecord> getRecords(String worldName) {
        List<DragonRecord> records = new ArrayList<>();
        ConfigurationSection section = data.getConfigurationSection("records." + worldName);
        if (section == null) return records;

        for (String key : section.getKeys(false)) {
            ConfigurationSection rec = section.getConfigurationSection(key);
            if (rec == null) continue;
            DragonRecord record = readRecordFromSection(rec);
            record.setWorldName(worldName);
            records.add(record);
        }
        return records;
    }

    /**
     * 追加一条击杀记录到指定世界。使用 maxKey+1 而非 size, 避免中间记录损坏导致覆盖。
     */
    public void addRecord(String worldName, DragonRecord record) {
        ConfigurationSection section = data.getConfigurationSection("records." + worldName);
        int nextKey = 0;
        if (section != null) {
            for (String key : section.getKeys(false)) {
                try {
                    int k = Integer.parseInt(key);
                    if (k >= nextKey) nextKey = k + 1;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        writeRecordToSection("records." + worldName + "." + nextKey, record);
        markDirty();
    }

    /**
     * 重置指定世界的记录 (保留全局计数器)。
     */
    public void resetWorld(String worldName) {
        data.set("records." + worldName, null);
        markDirty();
    }

    /**
     * 旧数据迁移: 首次加载时若检测到末地龙战已被击杀过且全局龙数为 0, 初始化为 1。
     * 避免在已杀过龙的服务器上首次安装插件时, 下次击杀被计为第 1 条龙。
     */
    public void migrateIfNeeded() {
        if (getGlobalDragonCounter() > 0) return;
        for (World world : Bukkit.getWorlds()) {
            if (world.getEnvironment() != World.Environment.THE_END) continue;
            var battle = world.getEnderDragonBattle();
            if (battle != null && battle.hasBeenPreviouslyKilled()) {
                setGlobalDragonCounter(1);
                logger.info("DragonMiao: 检测到世界 " + world.getName()
                        + " 已有击杀历史, 初始化全局龙数为 1。");
                return;
            }
        }
    }

    /**
     * 从 ConfigurationSection 读取 DragonRecord。
     */
    private DragonRecord readRecordFromSection(ConfigurationSection rec) {
        DragonRecord record = new DragonRecord();
        record.setGlobalIndex(rec.getInt("dragon-index", 0));
        record.setKillerName(rec.getString("killer", null));
        String uuidStr = rec.getString("killer-uuid", null);
        if (uuidStr != null && !uuidStr.isBlank()) {
            try {
                record.setKillerUuid(UUID.fromString(uuidStr));
            } catch (IllegalArgumentException ignored) {}
        }
        record.setKillTime(rec.getLong("kill-time", 0L));
        record.setEggIndex(rec.getInt("egg-index", 0));
        return record;
    }

    /**
     * 将 DragonRecord 写入指定路径的 ConfigurationSection。
     */
    private void writeRecordToSection(String base, DragonRecord record) {
        data.set(base + ".dragon-index", record.getGlobalIndex());
        data.set(base + ".killer", record.getKillerName());
        data.set(base + ".killer-uuid",
                record.getKillerUuid() != null ? record.getKillerUuid().toString() : null);
        data.set(base + ".kill-time", record.getKillTime());
        data.set(base + ".egg-index", record.getEggIndex());
    }
}
