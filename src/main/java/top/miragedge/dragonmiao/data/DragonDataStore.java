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
import java.util.Comparator;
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
 * v2 数据模型 (龙蛋编号 = 拾取时认领):
 * <ul>
 *   <li>global-dragon-counter: 全服累计击杀龙数 (仍为击杀顺序来源)</li>
 *   <li>global-egg-counter: 旧版计数器, v2 不再参与编号分配, 仅保留兼容</li>
 *   <li>records: 按 world 分组的击杀记录 (含 egg-index + claimed 认领状态)</li>
 *   <li>data-version: 数据结构版本, v2 迁移只执行一次</li>
 * </ul>
 */
public final class DragonDataStore {

    /** 当前数据结构版本。v2 = 「击杀后按排名编号, 击杀者拾取时认领」。 */
    public static final int DATA_VERSION = 2;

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
    }

    /**
     * 批量更新模式。期间 setter 仅标记 dirty, 不立即保存。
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
     * 每条记录附带 storageKey (world.key), 用于认领后回写。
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
            record.setStorageKey(worldName + "." + key);
            records.add(record);
        }
        return records;
    }

    /**
     * 读取全部世界的历史记录。
     */
    public List<DragonRecord> getAllRecords() {
        List<DragonRecord> records = new ArrayList<>();
        ConfigurationSection worlds = data.getConfigurationSection("records");
        if (worlds == null) return records;
        for (String worldName : worlds.getKeys(false)) {
            records.addAll(getRecords(worldName));
        }
        return records;
    }

    /**
     * 追加一条击杀记录到指定世界。使用 maxKey+1 而非 size, 避免中间记录损坏导致覆盖。
     * v2: 新记录默认 claimed=false。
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
     * 更新单条记录的认领状态 (claimed=true)。
     * 仅在记录加载自 data.yml (storageKey 非空) 时可回写。
     */
    public void updateRecordClaim(DragonRecord record) {
        if (record == null || record.getStorageKey() == null) return;
        data.set("records." + record.getStorageKey() + ".claimed", record.isClaimed());
        markDirty();
    }

    /**
     * 重置指定世界的记录 (保留全局计数器)。
     */
    public void resetWorld(String worldName) {
        data.set("records." + worldName, null);
        markDirty();
    }

    // ===== Migration =====

    /**
     * 旧数据迁移到 v2 (仅执行一次, 由 data-version 标记)。
     * <p>
     * 老系统在击杀时预分配编号但从未真正产出编号蛋, 因此:
     * <ol>
     *   <li>收集全部历史击杀记录, 按 (globalIndex, killTime) 排序 = 击杀先后顺序</li>
     *   <li>前 specialEggCount 条 → 依次编号 1..N 且 claimed=false (等待击杀者拾取认领)</li>
     *   <li>其余记录 → egg-index=0 (普通蛋), claimed=true (无编号可认领)</li>
     *   <li>修正全局龙数不低于已有记录最大编号, 防止新击杀编号重复</li>
     * </ol>
     * 同一个玩家击杀多条前 10 龙的历史情况: 每条记录独立编号,
     * 玩家拾取几枚蛋就依次认领几个编号 (按编号从小到大)。
     */
    public void migrateIfNeeded(int specialEggCount) {
        if (data.getInt("data-version", 0) >= DATA_VERSION) return;

        List<RecordRef> refs = collectAllRecordRefs();

        // 首装兜底: 无历史记录且全局龙数为 0, 但服务器原版龙战已被击杀过
        // (例如首次安装本插件) → 初始化全局龙数为 1, 避免下次击杀被误计为第 1 条龙
        if (refs.isEmpty() && getGlobalDragonCounter() == 0) {
            for (World world : Bukkit.getWorlds()) {
                if (world.getEnvironment() != World.Environment.THE_END) continue;
                var battle = world.getEnderDragonBattle();
                if (battle != null && battle.hasBeenPreviouslyKilled()) {
                    setGlobalDragonCounter(1);
                    logger.info("DragonMiao: 检测到世界 " + world.getName()
                            + " 已有击杀历史, 初始化全局龙数为 1。");
                    break;
                }
            }
        }

        // 按击杀顺序排序 (globalIndex 缺失/异常时退回 killTime)
        refs.sort(Comparator
                .comparingInt((RecordRef r) ->
                        r.record.getGlobalIndex() > 0 ? r.record.getGlobalIndex() : Integer.MAX_VALUE)
                .thenComparingLong(r -> r.record.getKillTime()));

        int numbered = 0;
        for (int i = 0; i < refs.size(); i++) {
            RecordRef ref = refs.get(i);
            DragonRecord r = ref.record;
            int rank = i + 1;
            if (rank <= specialEggCount) {
                r.setEggIndex(rank);
                r.setClaimed(false);
                numbered++;
            } else {
                r.setEggIndex(0);
                r.setClaimed(true);
            }
            data.set("records." + ref.path + ".egg-index", r.getEggIndex());
            data.set("records." + ref.path + ".claimed", r.isClaimed());
        }

        // 修正全局龙数 (不能小于已有记录的最大编号)
        int maxIndex = refs.stream()
                .mapToInt(ref -> ref.record.getGlobalIndex())
                .max().orElse(0);
        if (getGlobalDragonCounter() < maxIndex) {
            setGlobalDragonCounter(maxIndex);
        }

        data.set("data-version", DATA_VERSION);
        markDirty();
        logger.info("DragonMiao: 数据已迁移至 v" + DATA_VERSION
                + " (龙蛋编号=击杀者拾取时认领)。历史前 " + numbered
                + " 条击杀已生成未认领编号, 击杀者拾取龙蛋即可获得编号蛋。");
    }

    /** 收集全部记录及其存储路径 (用于迁移回写)。 */
    private List<RecordRef> collectAllRecordRefs() {
        List<RecordRef> refs = new ArrayList<>();
        ConfigurationSection worlds = data.getConfigurationSection("records");
        if (worlds == null) return refs;
        for (String worldName : worlds.getKeys(false)) {
            ConfigurationSection section = worlds.getConfigurationSection(worldName);
            if (section == null) continue;
            for (String key : section.getKeys(false)) {
                ConfigurationSection rec = section.getConfigurationSection(key);
                if (rec == null) continue;
                DragonRecord record = readRecordFromSection(rec);
                record.setWorldName(worldName);
                record.setStorageKey(worldName + "." + key);
                refs.add(new RecordRef(worldName + "." + key, record));
            }
        }
        return refs;
    }

    /** 记录 + 存储路径, 迁移时回写使用。 */
    private static final class RecordRef {
        final String path;
        final DragonRecord record;
        RecordRef(String path, DragonRecord record) {
            this.path = path;
            this.record = record;
        }
    }

    // ===== 内部读写 =====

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
        record.setClaimed(rec.getBoolean("claimed", false));
        return record;
    }

    private void writeRecordToSection(String base, DragonRecord record) {
        data.set(base + ".dragon-index", record.getGlobalIndex());
        data.set(base + ".killer", record.getKillerName());
        data.set(base + ".killer-uuid",
                record.getKillerUuid() != null ? record.getKillerUuid().toString() : null);
        data.set(base + ".kill-time", record.getKillTime());
        data.set(base + ".egg-index", record.getEggIndex());
        data.set(base + ".claimed", record.isClaimed());
    }
}