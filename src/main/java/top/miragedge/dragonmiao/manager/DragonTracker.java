package top.miragedge.dragonmiao.manager;

import org.bukkit.World;
import org.bukkit.entity.Player;
import top.miragedge.dragonmiao.data.DragonDataStore;
import top.miragedge.dragonmiao.model.DragonRecord;

import java.util.List;

/**
 * 龙生命周期追踪器。
 * <p>
 * 维护两类状态:
 * <ul>
 *   <li>全局编号 (跨世界共享): globalDragonCounter, globalEggCounter</li>
 *   <li>每世界状态: worldDragonCounter, currentDragonIndex, currentRespawnStart, isAlive, firstPlayerEnterTime</li>
 * </ul>
 * 所有状态由 DragonDataStore 持久化, 此处仅做编排逻辑。
 * <p>
 * 状态变更采用批量模式 (beginBatch/commitBatch) 合并保存, 减少文件 IO。
 */
public final class DragonTracker {

    private final DragonDataStore store;

    public DragonTracker(DragonDataStore store) {
        this.store = store;
    }

    /**
     * 龙复活事件触发。
     * <ul>
     *   <li>全局龙计数 +1 (得到新龙的 globalIndex)</li>
     *   <li>本世界龙计数 +1</li>
     *   <li>记录复活开始时间</li>
     *   <li>标记 isAlive = true</li>
     * </ul>
     *
     * @return 复活龙记录 (仅 globalIndex / worldName / respawnTime 有效)
     */
    public DragonRecord onDragonRespawn(World world) {
        String worldName = world.getName();
        long now = System.currentTimeMillis();

        int newGlobalIndex;
        int newWorldCount;
        store.beginBatch();
        try {
            newGlobalIndex = store.getGlobalDragonCounter() + 1;
            store.setGlobalDragonCounter(newGlobalIndex);

            newWorldCount = store.getWorldDragonCounter(worldName) + 1;
            store.setWorldDragonCounter(worldName, newWorldCount);

            store.setCurrentDragonIndex(worldName, newGlobalIndex);
            store.setCurrentRespawnStart(worldName, now);
            store.setAlive(worldName, true);
        } finally {
            store.commitBatch();
        }

        DragonRecord record = new DragonRecord(newGlobalIndex, worldName);
        record.setRespawnTime(now);
        return record;
    }

    /**
     * 龙被击杀事件触发。
     * <ul>
     *   <li>读取当前龙的 globalIndex (复活时已分配)</li>
     *   <li>读取复活开始时间, 计算存活时长</li>
     *   <li>标记 isAlive = false</li>
     * </ul>
     * <p>
     * 注意: 此方法不写 records 列表, 调用方需在分配 eggIndex 后调用 {@link #saveKilledRecord} 持久化。
     *
     * @return 完整击杀记录 (eggIndex 默认 0, 由调用方填充)
     */
    public DragonRecord onDragonKilled(World world, Player killer) {
        String worldName = world.getName();
        long now = System.currentTimeMillis();

        int dragonIndex;
        long respawnStart;
        boolean isFirstDragon;
        store.beginBatch();
        try {
            dragonIndex = store.getCurrentDragonIndex(worldName);
            respawnStart = store.getCurrentRespawnStart(worldName);

            // 首龙兜底: 若复活时间未记录 (例如服务器重启后龙被击杀), 使用首玩家进入末地时间
            if (respawnStart <= 0) {
                long firstEnter = store.getFirstPlayerEnterTime(worldName);
                respawnStart = (firstEnter > 0) ? firstEnter : now;
            }

            // 首龙判定: 该世界尚无任何击杀记录 (records 列表为空)
            // 比 worldDragonCounter==1 更准确, 避免迁移后 counter=1 但实际非首龙的情况
            isFirstDragon = store.getRecords(worldName).isEmpty();

            store.setAlive(worldName, false);
        } finally {
            store.commitBatch();
        }

        DragonRecord record = new DragonRecord(dragonIndex, worldName);
        record.setRespawnTime(respawnStart);
        record.setKillTime(now);
        record.computeDuration();

        if (killer != null) {
            record.setKillerName(killer.getName());
            record.setKillerUuid(killer.getUniqueId());
        } else {
            record.setKillerName("???");
        }
        record.setFirstDragon(isFirstDragon);

        return record;
    }

    /**
     * 持久化击杀记录 (在调用方分配完 eggIndex 后调用, 避免重复写入)。
     */
    public void saveKilledRecord(DragonRecord record) {
        store.addRecord(record.getWorldName(), record);
    }

    /**
     * 压入待分配龙蛋记录到队列。
     * <p>
     * 龙死亡时原版会生成龙蛋方块, 我们不碰方块,
     * 将记录压入队列, 玩家捡起 DRAGON_EGG 物品时弹出并加 lore。
     */
    public void pushPendingEgg(DragonRecord record) {
        store.pushPendingEgg(record);
    }

    /**
     * 弹出最早的待分配龙蛋记录 (FIFO)。队列空返回 null。
     */
    public DragonRecord popPendingEgg() {
        return store.popPendingEgg();
    }

    /**
     * 是否有待分配的龙蛋。
     */
    public boolean hasPendingEgg() {
        return store.hasPendingEgg();
    }

    /**
     * 玩家首次进入末地事件触发 (首龙兜底)。
     *
     * @return 首次进入则返回 true (调用方可用于触发首龙广播)
     */
    public boolean onPlayerEnterEnd(World world, Player player) {
        String worldName = world.getName();
        if (store.hasRecordedFirstEnter(worldName)) return false;

        // 只有当前没有存活龙且本世界从未击杀过龙时, 才记录首入时间
        if (store.isAlive(worldName)) return false;
        if (store.getWorldDragonCounter(worldName) > 0) return false;

        long now = System.currentTimeMillis();
        String playerName = player != null ? player.getName() : null;
        store.beginBatch();
        try {
            store.setFirstPlayerEnterTime(worldName, now);
            store.setRecordedFirstEnter(worldName, true);
            if (playerName != null) {
                store.setFirstPlayerName(worldName, playerName);
            }
        } finally {
            store.commitBatch();
        }
        return true;
    }

    /**
     * 当前是否有龙存活。
     */
    public boolean isAlive(String worldName) {
        return store.isAlive(worldName);
    }

    /**
     * 获取首玩家名 (用于首龙广播)。
     */
    public String getFirstPlayerName(String worldName) {
        return store.getFirstPlayerName(worldName);
    }

    /**
     * 获取首玩家进入末地时间 (用于首龙广播)。
     */
    public long getFirstPlayerEnterTime(String worldName) {
        return store.getFirstPlayerEnterTime(worldName);
    }

    public int getGlobalDragonCounter() {
        return store.getGlobalDragonCounter();
    }

    public int getGlobalEggCounter() {
        return store.getGlobalEggCounter();
    }

    public int getWorldDragonCounter(String worldName) {
        return store.getWorldDragonCounter(worldName);
    }

    public int getWorldEggCounter(String worldName) {
        return store.getWorldEggCounter(worldName);
    }

    /**
     * 获取指定世界所有历史记录 (供命令查看)。
     */
    public List<DragonRecord> getRecords(String worldName) {
        return store.getRecords(worldName);
    }
}
