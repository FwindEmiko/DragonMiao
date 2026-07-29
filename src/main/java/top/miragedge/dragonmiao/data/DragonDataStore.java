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
 * 线程安全策略 (v2 修订):
 * <ul>
 *   <li>FileConfiguration 非线程安全, 异步保存会与主线程 set 并发, 抛 ConcurrentModificationException</li>
 *   <li>data.yml 通常仅几 KB, 同步 IO 耗时 &lt; 10ms, 可接受</li>
 *   <li>所有读写均在主线程同步执行, 完全避免并发问题</li>
 *   <li>批量模式 (beginBatch/commitBatch) 合并多次 setter 为一次保存</li>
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
     * 同步保存到磁盘 (主线程调用)。文件较小, IO 耗时可接受。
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

    // ===== Per-world state =====

    public int getWorldDragonCounter(String worldName) {
        return data.getInt("worlds." + worldName + ".dragon-counter", 0);
    }

    public void setWorldDragonCounter(String worldName, int value) {
        data.set("worlds." + worldName + ".dragon-counter", value);
        markDirty();
    }

    public int getWorldEggCounter(String worldName) {
        return data.getInt("worlds." + worldName + ".egg-counter", 0);
    }

    public void setWorldEggCounter(String worldName, int value) {
        data.set("worlds." + worldName + ".egg-counter", value);
        markDirty();
    }

    public long getFirstPlayerEnterTime(String worldName) {
        return data.getLong("worlds." + worldName + ".first-player-enter-time", 0L);
    }

    public void setFirstPlayerEnterTime(String worldName, long value) {
        data.set("worlds." + worldName + ".first-player-enter-time", value);
        markDirty();
    }

    public boolean hasRecordedFirstEnter(String worldName) {
        return data.getBoolean("worlds." + worldName + ".has-recorded-first-enter", false);
    }

    public void setRecordedFirstEnter(String worldName, boolean value) {
        data.set("worlds." + worldName + ".has-recorded-first-enter", value);
        markDirty();
    }

    public long getCurrentRespawnStart(String worldName) {
        return data.getLong("worlds." + worldName + ".current-respawn-start", 0L);
    }

    public void setCurrentRespawnStart(String worldName, long value) {
        data.set("worlds." + worldName + ".current-respawn-start", value);
        markDirty();
    }

    /**
     * 当前存活龙的编号 (跨重启持久化, 用于复活时已分配的 index)。
     */
    public int getCurrentDragonIndex(String worldName) {
        return data.getInt("worlds." + worldName + ".current-dragon-index", 0);
    }

    public void setCurrentDragonIndex(String worldName, int value) {
        data.set("worlds." + worldName + ".current-dragon-index", value);
        markDirty();
    }

    public boolean isAlive(String worldName) {
        return data.getBoolean("worlds." + worldName + ".is-alive", false);
    }

    public void setAlive(String worldName, boolean value) {
        data.set("worlds." + worldName + ".is-alive", value);
        markDirty();
    }

    public String getFirstPlayerName(String worldName) {
        return data.getString("worlds." + worldName + ".first-player-name", null);
    }

    public void setFirstPlayerName(String worldName, String name) {
        data.set("worlds." + worldName + ".first-player-name", name);
        markDirty();
    }

    // ===== Records =====

    /**
     * 读取指定世界所有历史记录 (按写入顺序)。
     */
    public List<DragonRecord> getRecords(String worldName) {
        List<DragonRecord> records = new ArrayList<>();
        ConfigurationSection section = data.getConfigurationSection("worlds." + worldName + ".records");
        if (section == null) return records;

        for (String key : section.getKeys(false)) {
            ConfigurationSection rec = section.getConfigurationSection(key);
            if (rec == null) continue;
            DragonRecord record = readRecordFromSection(rec);
            // records 列表中 worldName 来自参数, 覆盖 section 中可能的空值
            record.setWorldName(worldName);
            records.add(record);
        }
        return records;
    }

    /**
     * 追加一条击杀记录到指定世界。使用 maxKey+1 而非 size, 避免中间记录损坏导致覆盖。
     */
    public void addRecord(String worldName, DragonRecord record) {
        ConfigurationSection section = data.getConfigurationSection("worlds." + worldName + ".records");
        int nextKey = 0;
        if (section != null) {
            for (String key : section.getKeys(false)) {
                try {
                    int k = Integer.parseInt(key);
                    if (k >= nextKey) nextKey = k + 1;
                } catch (NumberFormatException ignored) {
                    // 非数字 key 跳过
                }
            }
        }
        writeRecordToSection("worlds." + worldName + ".records." + nextKey, record);
        markDirty();
    }

    /**
     * 重置指定世界的所有数据 (保留全局计数器)。
     */
    public void resetWorld(String worldName) {
        data.set("worlds." + worldName, null);
        markDirty();
    }

    /**
     * 旧数据迁移: 首次加载时若检测到末地龙战已被击杀过且无计数, 初始化为 1。
     * 同时标记 hasRecordedFirstEnter=true, 避免首入末地兜底误触发。
     */
    public void migrateIfNeeded() {
        for (World world : Bukkit.getWorlds()) {
            if (world.getEnvironment() != World.Environment.THE_END) continue;
            String name = world.getName();
            if (getWorldDragonCounter(name) == 0) {
                var battle = world.getEnderDragonBattle();
                if (battle != null && battle.hasBeenPreviouslyKilled()) {
                    beginBatch();
                    try {
                        setWorldDragonCounter(name, 1);
                        setRecordedFirstEnter(name, true);
                    } finally {
                        commitBatch();
                    }
                    logger.info("DragonMiao: 检测到世界 " + name
                            + " 已有击杀历史, 初始化龙计数为 1。");
                }
            }
        }
    }

    // ===== Pending Eggs (待分配编号队列) =====
    // 龙死亡时原版会生成龙蛋方块, 我们不碰方块。
    // 击杀记录压入此队列, 玩家捡起 DRAGON_EGG 物品时弹出并给物品加 lore。

    /**
     * 压入一个待分配的龙蛋记录 (FIFO 队列)。
     */
    public void pushPendingEgg(DragonRecord record) {
        ConfigurationSection section = data.getConfigurationSection("pending-eggs");
        int nextKey = 0;
        if (section != null) {
            for (String key : section.getKeys(false)) {
                try {
                    int k = Integer.parseInt(key);
                    if (k >= nextKey) nextKey = k + 1;
                } catch (NumberFormatException ignored) {}
            }
        }
        writeRecordToSection("pending-eggs." + nextKey, record);
        markDirty();
    }

    /**
     * 弹出最早的待分配龙蛋记录 (FIFO)。
     *
     * @return 记录, 队列空返回 null
     */
    public DragonRecord popPendingEgg() {
        ConfigurationSection section = data.getConfigurationSection("pending-eggs");
        if (section == null) return null;

        Integer minKey = null;
        for (String key : section.getKeys(false)) {
            try {
                int k = Integer.parseInt(key);
                if (minKey == null || k < minKey) minKey = k;
            } catch (NumberFormatException ignored) {}
        }
        if (minKey == null) return null;

        ConfigurationSection rec = section.getConfigurationSection(String.valueOf(minKey));
        if (rec == null) return null;

        DragonRecord record = readRecordFromSection(rec);
        data.set("pending-eggs." + minKey, null);
        markDirty();
        return record;
    }

    /**
     * 待分配队列是否为空。
     */
    public boolean hasPendingEgg() {
        ConfigurationSection section = data.getConfigurationSection("pending-eggs");
        return section != null && !section.getKeys(false).isEmpty();
    }

    /**
     * 从 ConfigurationSection 读取 DragonRecord。
     */
    private DragonRecord readRecordFromSection(ConfigurationSection rec) {
        DragonRecord record = new DragonRecord();
        record.setGlobalIndex(rec.getInt("dragon-index", 0));
        record.setWorldName(rec.getString("world", ""));
        record.setKillerName(rec.getString("killer", null));
        String uuidStr = rec.getString("killer-uuid", null);
        if (uuidStr != null && !uuidStr.isBlank()) {
            try {
                record.setKillerUuid(UUID.fromString(uuidStr));
            } catch (IllegalArgumentException ignored) {}
        }
        record.setKillTime(rec.getLong("kill-time", 0L));
        record.setRespawnTime(rec.getLong("respawn-time", 0L));
        record.setDurationSeconds(rec.getLong("duration-seconds", 0L));
        record.setEggIndex(rec.getInt("egg-index", 0));
        record.setFirstDragon(rec.getBoolean("first-dragon", false));
        return record;
    }

    /**
     * 将 DragonRecord 写入指定路径的 ConfigurationSection。
     */
    private void writeRecordToSection(String base, DragonRecord record) {
        data.set(base + ".dragon-index", record.getGlobalIndex());
        data.set(base + ".world", record.getWorldName());
        data.set(base + ".killer", record.getKillerName());
        data.set(base + ".killer-uuid",
                record.getKillerUuid() != null ? record.getKillerUuid().toString() : null);
        data.set(base + ".kill-time", record.getKillTime());
        data.set(base + ".respawn-time", record.getRespawnTime());
        data.set(base + ".duration-seconds", record.getDurationSeconds());
        data.set(base + ".egg-index", record.getEggIndex());
        data.set(base + ".first-dragon", record.isFirstDragon());
    }
}
