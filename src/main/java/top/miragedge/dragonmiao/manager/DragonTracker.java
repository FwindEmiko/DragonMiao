package top.miragedge.dragonmiao.manager;

import org.bukkit.World;
import org.bukkit.entity.Player;
import top.miragedge.dragonmiao.config.DragonMiaoConfig;
import top.miragedge.dragonmiao.data.DragonDataStore;
import top.miragedge.dragonmiao.model.DragonRecord;

import java.util.List;

/**
 * 龙生命周期追踪器 (精简版, 合并原 EggRegistry 职责)。
 * <p>
 * 仅负责击杀时的计数与编号分配, 不再追踪复活/存活/首龙状态。
 * <ul>
 *   <li>{@link #onDragonKilled} - 全局龙计数 +1, 返回击杀记录</li>
 *   <li>{@link #assignEggIndex} - 全局蛋计数 +1, 返回蛋编号 (1-N 特殊 / 0 普通)</li>
 *   <li>{@link #saveKilledRecord} - 持久化记录</li>
 * </ul>
 * <p>
 * 龙蛋编号通过 PDC 直接绑定到方块/物品 (见 {@link top.miragedge.dragonmiao.listener.EggLifecycleListener}),
 * 不再使用 pending 队列 - PDC 跟随方块↔物品转换, 无乱序风险。
 * <p>
 * 状态变更采用批量模式 (beginBatch/commitBatch) 合并保存, 减少文件 IO。
 */
public final class DragonTracker {

    private final DragonDataStore store;
    private final DragonMiaoConfig config;

    public DragonTracker(DragonDataStore store, DragonMiaoConfig config) {
        this.store = store;
        this.config = config;
    }

    /**
     * 龙被击杀事件触发。
     * <ul>
     *   <li>全局龙计数 +1 (得到新龙的 globalIndex)</li>
     *   <li>填充 killer / killTime / worldName</li>
     * </ul>
     *
     * @return 击杀记录 (eggIndex 默认 0, 由调用方通过 {@link #assignEggIndex} 填充)
     */
    public DragonRecord onDragonKilled(World world, Player killer) {
        String worldName = world.getName();
        long now = System.currentTimeMillis();

        int newGlobalIndex;
        store.beginBatch();
        try {
            newGlobalIndex = store.getGlobalDragonCounter() + 1;
            store.setGlobalDragonCounter(newGlobalIndex);
        } finally {
            store.commitBatch();
        }

        DragonRecord record = new DragonRecord(newGlobalIndex, worldName);
        record.setKillTime(now);

        if (killer != null) {
            record.setKillerName(killer.getName());
            record.setKillerUuid(killer.getUniqueId());
        } else {
            record.setKillerName("???");
        }

        return record;
    }

    /**
     * 分配新的龙蛋编号。
     * <ul>
     *   <li>全局蛋计数 +1</li>
     *   <li>若新计数 &lt;= specialEggCount, 返回新计数 (1-N, 带 lore)</li>
     *   <li>否则返回 0 (普通蛋)</li>
     * </ul>
     *
     * @return eggIndex (1-N 特殊 / 0 普通)
     */
    public int assignEggIndex() {
        int newGlobalEgg;
        store.beginBatch();
        try {
            newGlobalEgg = store.getGlobalEggCounter() + 1;
            store.setGlobalEggCounter(newGlobalEgg);
        } finally {
            store.commitBatch();
        }

        int specialCount = config.getSpecialEggCount();
        if (specialCount > 0 && newGlobalEgg <= specialCount) {
            return newGlobalEgg;
        }
        return 0;
    }

    /**
     * 持久化击杀记录 (在调用方分配完 eggIndex 后调用)。
     */
    public void saveKilledRecord(DragonRecord record) {
        store.addRecord(record.getWorldName(), record);
    }

    public int getGlobalDragonCounter() {
        return store.getGlobalDragonCounter();
    }

    public int getGlobalEggCounter() {
        return store.getGlobalEggCounter();
    }

    /**
     * 获取指定世界所有历史记录 (供命令查看)。
     */
    public List<DragonRecord> getRecords(String worldName) {
        return store.getRecords(worldName);
    }
}
