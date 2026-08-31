package top.miragedge.dragonmiao.manager;

import org.bukkit.World;
import org.bukkit.entity.Player;
import top.miragedge.dragonmiao.config.DragonMiaoConfig;
import top.miragedge.dragonmiao.data.DragonDataStore;
import top.miragedge.dragonmiao.model.DragonRecord;

import java.util.Comparator;
import java.util.List;

/**
 * 龙生命周期追踪器 - v2 (龙蛋编号 = 击杀者拾取时认领)。
 * <p>
 * 职责:
 * <ul>
 *   <li>{@link #beginKill} + {@link #saveKilledRecord} + {@link #commitKill} -
 *       击杀流程 (计数 + 落库合并为同一 batch 一次写盘, 消除崩溃编号空洞)</li>
 *   <li>{@link #findClaimableRecordFor} - 查找某玩家的未认领编号记录</li>
 *   <li>{@link #claimEgg} - 认领该编号 (持久化 claimed=true)</li>
 * </ul>
 * <p>
 * v2 关键简化: 不再维护全局蛋计数器 / pending 队列 / 击杀时操作蛋方块。
 * 编号在击杀时按「全服击杀排名」确定 (rank ≤ specialEggCount → egg-index = rank, 否则 0),
 * 只有对应击杀者「拾取龙蛋物品」时才认领生效 (见 EggLifecycleListener)。
 * 编号还可由 DragonDataStore.syncEggIndexes 在启动/reload 时幂等重算,
 * 以兼容 special-egg-count 配置的后续调整。
 */
public final class DragonTracker {

    private final DragonDataStore store;
    private final DragonMiaoConfig config;

    public DragonTracker(DragonDataStore store, DragonMiaoConfig config) {
        this.store = store;
        this.config = config;
    }

    /**
     * 击杀流程开始: 进入批量模式 + 全局龙计数 +1 (未落盘)。
     * 必须与 {@link #commitKill} 配对, 建议 try-finally 包裹。
     *
     * @return 击杀记录 (egg-index 已按排名确定, claimed=false)
     */
    public DragonRecord beginKill(World world, Player killer) {
        String worldName = world.getName();
        long now = System.currentTimeMillis();

        store.beginBatch();
        int newGlobalIndex = store.getGlobalDragonCounter() + 1;
        store.setGlobalDragonCounter(newGlobalIndex); // batching: 仅标记 dirty

        DragonRecord record = new DragonRecord(newGlobalIndex, worldName);
        record.setKillTime(now);

        if (killer != null) {
            record.setKillerName(killer.getName());
            record.setKillerUuid(killer.getUniqueId());
        } else {
            record.setKillerName("???");
        }

        // 编号 = 击杀排名, 前 N 条龙带编号, 其余普通蛋
        int specialCount = config.getSpecialEggCount();
        record.setEggIndex(newGlobalIndex >= 1 && newGlobalIndex <= specialCount
                ? newGlobalIndex : 0);
        record.setClaimed(false);

        return record;
    }

    /**
     * 持久化击杀记录 (仍在批量模式内, 不立即写盘)。
     */
    public void saveKilledRecord(DragonRecord record) {
        store.addRecord(record.getWorldName(), record);
    }

    /**
     * 提交击杀批次: 计数 + 记录一次写盘。
     */
    public void commitKill() {
        store.commitBatch();
    }

    /**
     * 查找该玩家可认领的编号蛋记录。
     * <p>
     * 条件:
     * <ul>
     *   <li>egg-index 1~specialEggCount (前 N 条龙的记录)</li>
     *   <li>未被认领 (claimed=false)</li>
     *   <li>击杀者 == 该玩家</li>
     * </ul>
     * 多个记录 (同一玩家击杀多条前 N 龙) 时按编号从小到大取最早一个认领。
     *
     * @return 可认领记录, 无则 null
     */
    public DragonRecord findClaimableRecordFor(Player player) {
        if (player == null) return null;

        List<DragonRecord> all = store.getAllRecords();
        return all.stream()
                .filter(r -> r.getEggIndex() >= 1
                        && r.getEggIndex() <= config.getSpecialEggCount())
                .filter(r -> !r.isClaimed())
                .filter(r -> isSamePlayer(r, player))
                .min(Comparator.comparingInt(DragonRecord::getEggIndex))
                .orElse(null);
    }

    /**
     * 认领编号 (持久化 claimed=true), 认领后该玩家重复拾取普通蛋不再编号。
     */
    public void claimEgg(DragonRecord record) {
        record.setClaimed(true);
        store.updateRecordClaim(record);
    }

    /**
     * 击杀者匹配: UUID 优先且排他 (防改名者冒领)。
     * 仅当记录无 UUID (历史/迁移数据) 时才按名字兜底 (忽略大小写)。
     */
    private boolean isSamePlayer(DragonRecord record, Player player) {
        if (record.getKillerUuid() != null) {
            return player.getUniqueId().equals(record.getKillerUuid());
        }
        String name = record.getKillerName();
        return name != null
                && !"???".equals(name)
                && name.equalsIgnoreCase(player.getName());
    }

    /**
     * 已认领的编号蛋数量 (全局, 跨世界)。
     */
    public long getClaimedEggCount() {
        int special = config.getSpecialEggCount();
        return store.getAllRecords().stream()
                .filter(r -> r.getEggIndex() >= 1
                        && r.getEggIndex() <= special
                        && r.isClaimed())
                .count();
    }

    public int getGlobalDragonCounter() {
        return store.getGlobalDragonCounter();
    }

    /**
     * 获取指定世界所有历史记录 (供命令查看)。
     */
    public List<DragonRecord> getRecords(String worldName) {
        return store.getRecords(worldName);
    }
}