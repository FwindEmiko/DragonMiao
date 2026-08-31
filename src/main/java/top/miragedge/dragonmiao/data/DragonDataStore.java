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
 *   <li>global-dragon-counter: 全服累计击杀龙数 (击杀顺序来源)</li>
 *   <li>global-egg-counter: 旧版计数器, v2 不再参与编号分配, 仅保留兼容</li>
 *   <li>records: 按 world 分组的击杀记录 (egg-index + claimed 认领状态)</li>
 *   <li>data-version: 数据结构版本, v2 迁移只执行一次</li>
 * </ul>
 * <p>
 * 世界名编码: Minecraft 世界名可能包含 '.' (如 end.world), 而 YamlConfiguration
 * 用点号作为路径分隔符, 直接拼接 records.&lt;world&gt;.&lt;key&gt; 会被错误分割。
 * 所有记录分组的路径 key 统一经 {@link #encWorld} 转义 ('.' → %2E, '%' → %25),
 * 读取时 {@link #decWorld} 还原, 兼容已存在的无点世界名数据。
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

    // ===== 世界名路径编码 =====

    /** 世界名 → 安全的分组 key ('.' 与 '%' 转义, 防 YamlConfiguration 点路径分割)。 */
    private static String encWorld(String worldName) {
        if (worldName == null) return "";
        return worldName.replace("%", "%25").replace(".", "%2E");
    }

    /** 分组 key → 世界名 (还原转义)。 */
    private static String decWorld(String key) {
        if (key == null) return "";
        return key.replace("%2E", ".").replace("%25", "%");
    }

    // ===== 批量模式 =====

    public void beginBatch() {
        batching = true;
    }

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
     * 读取指定世界所有历史记录。每条记录附带 storageKey (encWorld.key) 用于认领回写。
     */
    public List<DragonRecord> getRecords(String worldName) {
        List<DragonRecord> records = new ArrayList<>();
        ConfigurationSection section = data.getConfigurationSection("records." + encWorld(worldName));
        if (section == null) return records;

        for (String key : section.getKeys(false)) {
            ConfigurationSection rec = section.getConfigurationSection(key);
            if (rec == null) continue;
            DragonRecord record = readRecordFromSection(rec);
            record.setWorldName(worldName);
            record.setStorageKey(encWorld(worldName) + "." + key);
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
        for (String worldKey : worlds.getKeys(false)) {
            records.addAll(getRecords(decWorld(worldKey)));
        }
        return records;
    }

    /**
     * 追加一条击杀记录到指定世界。使用 maxKey+1 而非 size, 避免中间记录损坏导致覆盖。
     * v2: 新记录默认 claimed=false。
     */
    public void addRecord(String worldName, DragonRecord record) {
        String enc = encWorld(worldName);
        ConfigurationSection section = data.getConfigurationSection("records." + enc);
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
        record.setStorageKey(enc + "." + nextKey);
        writeRecordToSection("records." + enc + "." + nextKey, record);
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
        data.set("records." + encWorld(worldName), null);
        markDirty();
    }

    // ===== Migration & sync =====

    /**
     * 旧数据迁移到 v2 (仅执行一次, 由 data-version 标记):
     * <ol>
     *   <li>首装兜底: 无记录且计数为 0 时, 若世界龙战 hasBeenPreviouslyKilled 则计数置 1
     *       (注意: 该 API 只有布尔, 无法得知历史真实击杀数, 日志会提示手动修正)</li>
     *   <li>计数器下限修正: 全局龙数 ≥ max(记录条数, 记录最大 globalIndex), 防止新击杀编号重复</li>
     *   <li>写入 data-version=2</li>
     * </ol>
     * 编号分配不在迁移中做, 统一由 {@link #syncEggIndexes} 幂等处理 (启动与 reload 都会执行)。
     */
    public void migrateIfNeeded(int specialEggCount) {
        if (data.getInt("data-version", 0) >= DATA_VERSION) return;

        // 旧嵌套布局迁移必须在收集记录之前 (否则中间层小节会被误当记录)
        rekeyLegacyNestedWorlds();

        List<RecordRef> refs = collectAllRecordRefs();

        // 首装兜底 (仅无历史记录时)
        if (refs.isEmpty() && getGlobalDragonCounter() == 0) {
            for (World world : Bukkit.getWorlds()) {
                if (world.getEnvironment() != World.Environment.THE_END) continue;
                var battle = world.getEnderDragonBattle();
                if (battle != null && battle.hasBeenPreviouslyKilled()) {
                    setGlobalDragonCounter(1);
                    logger.warning("DragonMiao: 检测到世界 " + world.getName()
                            + " 已有击杀历史, 全局龙数初始化为 1。"
                            + " 若实际历史击杀数大于 1, 请手动修改 data.yml 的 global-dragon-counter!");
                    break;
                }
            }
        }

        // 计数器下限修正: 不能小于已有记录条数/最大编号
        int maxIndex = refs.stream()
                .mapToInt(r -> r.record.getGlobalIndex())
                .max().orElse(0);
        int floor = Math.max(refs.size(), maxIndex);
        if (getGlobalDragonCounter() < floor) {
            setGlobalDragonCounter(floor);
            logger.info("DragonMiao: 全局龙数已修正为 " + floor
                    + " (记录数=" + refs.size() + ", 最大编号=" + maxIndex + ")");
        }

        data.set("data-version", DATA_VERSION);
        markDirty();
        logger.info("DragonMiao: 数据已升级至 v" + DATA_VERSION
                + " (龙蛋编号=击杀者拾取时认领, special-egg-count=" + specialEggCount + ")。");
    }

    /**
     * 幂等编号同步 (启动与 /dragonmiao reload 均调用)。
     * <p>
     * 编号 = 全服击杀排序 rank, 与配置 special-egg-count 无关; 认领资格 = rank ≤ 当前 N。
     * <ul>
     *   <li>未认领记录: egg-index = rank ≤ N ? rank : 0</li>
     *   <li>占位记录 (claimed=true 且 egg-index=0 且 rank ≤ N): 只可能是迁移占位
     *       (v2 真实认领只发生在 egg-index≥1), 重置为未认领并补编号 ——
     *       这解决了「先以 N=10 迁移、后改 N=20」时历史记录 11..20 无法认领的问题</li>
     *   <li>已认领记录 (claimed=true 且 egg-index≥1): 编号已固化到已发放的蛋上, 绝不触碰</li>
     * </ul>
     */
    public void syncEggIndexes(int specialEggCount) {
        List<RecordRef> refs = collectAllRecordRefs();
        refs.sort(Comparator
                .comparingInt((RecordRef r) ->
                        r.record.getGlobalIndex() > 0 ? r.record.getGlobalIndex() : Integer.MAX_VALUE)
                .thenComparingLong(r -> r.record.getKillTime()));

        // 第一遍: 收集已认领固化编号 (认领后编号永不变, 绝不触碰)
        java.util.Set<Integer> taken = new java.util.HashSet<>();
        for (RecordRef ref : refs) {
            if (ref.record.isClaimed() && ref.record.getEggIndex() >= 1) {
                taken.add(ref.record.getEggIndex());
            }
        }

        boolean changed = false;
        int nextFree = 1;
        for (int i = 0; i < refs.size(); i++) {
            RecordRef ref = refs.get(i);
            DragonRecord r = ref.record;
            int rank = i + 1;
            String base = "records." + ref.path;

            // 资格判定: 正常数据按 globalIndex (reset/空洞后也不会重排撞号);
            // globalIndex 缺失 (<=0, 老数据) 时退回排序 rank
            boolean eligible = (r.getGlobalIndex() >= 1)
                    ? r.getGlobalIndex() <= specialEggCount
                    : rank <= specialEggCount;

            if (r.isClaimed() && r.getEggIndex() >= 1) {
                continue; // 已认领固化编号: 不触碰
            }

            if (eligible) {
                // 分配「最小未占用编号」, 避免与已固化编号重复
                while (taken.contains(nextFree)) nextFree++;
                int assigned = nextFree;
                taken.add(nextFree);
                nextFree++;

                if (r.isClaimed() && r.getEggIndex() == 0) {
                    // 迁移占位 (claimed 但从未真正认领) → 恢复未认领并补编号
                    data.set(base + ".claimed", false);
                    r.setClaimed(false);
                    changed = true;
                }
                if (r.getEggIndex() != assigned) {
                    data.set(base + ".egg-index", assigned);
                    changed = true;
                }
                r.setEggIndex(assigned);
            } else {
                // 不具资格: 未认领记录编号归 0 (已认领固化不受影响)
                if (r.getEggIndex() != 0) {
                    data.set(base + ".egg-index", 0);
                    changed = true;
                }
                r.setEggIndex(0);
            }
        }

        if (changed) {
            markDirty();
            logger.info("DragonMiao: 编号同步完成 (special-egg-count=" + specialEggCount
                    + ", 记录 " + refs.size() + " 条)。");
        }
    }

    /** 收集全部记录及其存储路径 (用于迁移/同步回写)。 */
    private List<RecordRef> collectAllRecordRefs() {
        List<RecordRef> refs = new ArrayList<>();
        ConfigurationSection worlds = data.getConfigurationSection("records");
        if (worlds == null) return refs;
        for (String worldKey : worlds.getKeys(false)) {
            ConfigurationSection section = worlds.getConfigurationSection(worldKey);
            if (section == null) continue;
            for (String key : section.getKeys(false)) {
                ConfigurationSection rec = section.getConfigurationSection(key);
                if (rec == null) continue;
                DragonRecord record = readRecordFromSection(rec);
                record.setWorldName(decWorld(worldKey));
                record.setStorageKey(worldKey + "." + key);
                refs.add(new RecordRef(worldKey + "." + key, record));
            }
        }
        return refs;
    }

    /**
     * 一次性迁移旧嵌套布局 (世界名含 '.' 时旧数据被 YamlConfiguration 展开为多层路径)。
     * 递归把最内层记录区复制到 encWorld 单键路径, 并删除旧嵌套。
     */
    private void rekeyLegacyNestedWorlds() {
        ConfigurationSection worlds = data.getConfigurationSection("records");
        if (worlds == null) return;
        for (String topKey : worlds.getKeys(false)) {
            rekeyLegacyLevel(worlds, topKey, new ArrayList<>());
        }
    }

    /** 递归: segments 记录当前世界名片段 (明文), 直到遇到记录区 (数字子键的 section) 才重定位。 */
    private void rekeyLegacyLevel(ConfigurationSection parent, String key, List<String> segments) {
        ConfigurationSection sub = parent.getConfigurationSection(key);
        if (sub == null) return;

        // 记录区判定: 存在「数字子键且该子键是 section」(即 rec 字段结构)
        boolean isRecordZone = false;
        for (String child : sub.getKeys(false)) {
            if (isNumeric(child) && sub.getConfigurationSection(child) != null) {
                isRecordZone = true;
                break;
            }
        }

        if (isRecordZone && !segments.isEmpty()) {
            // 到达记录区 (旧嵌套): 复制到 enc 路径后删除旧路径
            String realWorld = String.join(".", segments);
            String enc = encWorld(realWorld);
            for (String rk : sub.getKeys(false)) {
                ConfigurationSection rec = sub.getConfigurationSection(rk);
                if (rec == null) continue;
                for (String field : rec.getKeys(false)) {
                    data.set("records." + enc + "." + rk + "." + field, rec.get(field));
                }
            }
            data.set("records." + String.join(".", segments), null);
            logger.info("DragonMiao: 已迁移旧嵌套世界分组合并到记录路径 (world=" + realWorld + ")");
            return;
        }

        // 非记录区: 递归所有含子 section 的键 (含数字段, 兼容 "a.2.c" 这类世界名)
        for (String child : sub.getKeys(false)) {
            ConfigurationSection childSub = sub.getConfigurationSection(child);
            if (childSub == null) continue;
            List<String> next = new ArrayList<>(segments);
            next.add(child);
            rekeyLegacyLevel(sub, child, next);
        }
    }

    private static boolean isNumeric(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) return false;
        }
        return true;
    }

    /** 记录 + 存储路径, 迁移/同步回写使用。 */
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