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
 *   <li>{@link #onDragonKilled} - 全局龙计数 +1, 按击杀排名确定蛋编号 (前 N 条龙编号, 其余 0)</li>
 *   <li>{@link #findClaimableRecordFor} - 查找某玩家的未认领编号记录</li>
 *   <li>{@link #claimEgg} - 认领该编号 (持久化 claimed=true)</li>
 *   <li>{@link #saveKilledRecord} - 持久化击杀记录</li>
 * </ul>
 * <p>
 * v2 关键简化: 不再维护全局蛋计数器 / pending 队列 / 击杀时操作蛋方块。
 * 编号在击杀时按「全服击杀排名」直接确定 (第 1~N 条龙 → 编号 1~N),
 * 但只有对应击杀者「拾取龙蛋物品」时才认领生效 (见 EggLifecycleListener) ——
 * 与龙战数据包如何生成蛋完全解耦, 也不存在双倍掉蛋问题。
 */
public final class DragonTracker {

    private final DragonDataStore store;
    private final DragonMiaoConfig config;

    public DragonTracker(DragonDataStore store, DragonMiaoConfig config) {
        this.store = store;
        this.config = config;
    }

    /**
     * 龙被击杀事件触发 (主线程, 由 DragonDeathListener 延迟 1 tick 后调用)。
     * <ul>
     *   <li>全局龙计数 +1 (得到新龙的 globalIndex = 全服击杀排名)</li>
     *   <li>排名 ≤ specialEggCount → 该龙有编号蛋 (egg-index = 排名)</li>
     *   <li>否则 → 普通蛋 (egg-index = 0)</li>
     *   <li>填充 killer / killTime / worldName / claimed=false</li>
     * </ul>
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

        // 编号 = 击杀排名, 前 N 条龙带编号, 其余普通蛋
        int specialCount = config.getSpecialEggCount();
        record.setEggIndex(newGlobalIndex >= 1 && newGlobalIndex <= specialCount
                ? newGlobalIndex : 0);
        record.setClaimed(false);

        return record;
    }

    /**
     * 持久化击杀记录。
     */
    public void saveKilledRecord(DragonRecord record) {
        store.addRecord(record.getWorldName(), record);
    }

    /**
     * 查找该玩家可认领的编号蛋记录。
     * <p>
     * 仅在游戏的击杀记录中找 (兼容历史数据):
     * <ul>
     *   <li>egg-index 1~specialEggCount (前 N 条龙的记录)</li>
     *   <li>未被认领 (claimed=false)</li>
     *   <li>击杀者 == 该玩家 (UUID 优先, 历史无 UUID 数据时按名字)</li>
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
     * 击杀者匹配: UUID 优先, 历史无 UUID 时按名字 (忽略大小写)。
     */
    private boolean isSamePlayer(DragonRecord record, Player player) {
        if (record.getKillerUuid() != null
                && player.getUniqueId().equals(record.getKillerUuid())) {
            return true;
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
        return store.getAllRecords().stream()
                .filter(r -> r.getEggIndex() >= 1 && r.isClaimed())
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
