package top.miragedge.dragonmiao.listener;

import org.bukkit.World;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitRunnable;
import top.miragedge.dragonmiao.config.DragonMiaoConfig;
import top.miragedge.dragonmiao.manager.BroadcastManager;
import top.miragedge.dragonmiao.manager.DragonTracker;
import top.miragedge.dragonmiao.model.DragonRecord;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * 末影龙死亡事件监听器 (v2 简化版)。
 * <p>
 * v2 变化: <b>击杀时不再生成/操作龙蛋方块</b> —— 龙蛋由原版/龙战数据包自行生成,
 * 本插件的编号逻辑完全移到「击杀者拾取龙蛋物品时」 (见 {@link EggLifecycleListener}),
 * 彻底消除与数据包蛋生成逻辑耦合导致的「双倍蛋 / 编号不生效」问题。
 * <p>
 * 流程:
 * <ol>
 *   <li>过滤 EnderDragon + THE_END 三重校验</li>
 *   <li>双重幂等防护 (见下)</li>
 *   <li>同步阶段捕获 killer</li>
 *   <li>延迟 1 tick 等原版死亡流程结束</li>
 *   <li>调用 Tracker.onDragonKilled 计数 (击杀排名 → 蛋编号 1-N 或普通)</li>
 *   <li>广播击杀消息 + 音效</li>
 *   <li>saveKilledRecord 持久化</li>
 * </ol>
 * <p>
 * <b>双重防护 (防刷龙蛋, 关键)</b>:
 * 服务器使用自定义数据包修改龙战, 会在龙还活着时定期触发<b>假</b> {@link EntityDeathEvent}
 * (实测约 35 秒一次)。若直接处理, 每次假死都会计数, 导致统计/编号数据错误。
 * <ul>
 *   <li>防护 1 - UUID 幂等: 同一只龙的死亡只处理一次 (防真死时同一 tick 多次事件)</li>
 *   <li>防护 2 - 存活状态校验: 真死 health=0 && isDead=true; 假死龙还活着 health&gt;0
 *       或 isDead=false。此校验在 UUID 标记之前执行, 假死不占 UUID 槽位,
 *       不影响后续真死处理 (无论 UUID 是否变化)</li>
 * </ul>
 * <p>
 * 延迟任务用 try-catch 包裹, 防止异常静默丢失。
 */
public final class DragonDeathListener implements Listener {

    /**
     * 延迟 tick 数。延迟 1 tick 等原版死亡流程结束。v2 不再需要读取传送门位置,
     * 仅保留 1 tick 缓冲以防与原版/数据包流程竞争 (保持与原实现一致的时机)。
     */
    private static final int DEATH_DELAY_TICKS = 1;

    /**
     * 已处理死亡的龙 UUID 集合上限, 超限清理。
     * 龙战低频, 200 条足够; 超限时直接清空 (历史记录已持久化到 data.yml, 不影响统计)。
     */
    private static final int PROCESSED_IDS_LIMIT = 200;

    private final Plugin plugin;
    private final DragonMiaoConfig config;
    private final DragonTracker tracker;
    private final BroadcastManager broadcastManager;

    /**
     * 已处理死亡的龙 UUID 集合, 防止同一只龙多次 EntityDeathEvent 重复计数。
     */
    private final Set<UUID> processedDragonIds = ConcurrentHashMap.newKeySet();

    public DragonDeathListener(Plugin plugin,
                                DragonMiaoConfig config,
                                DragonTracker tracker,
                                BroadcastManager broadcastManager) {
        this.plugin = plugin;
        this.config = config;
        this.tracker = tracker;
        this.broadcastManager = broadcastManager;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onEnderDragonDeath(EntityDeathEvent event) {
        if (!config.isEnabled()) return;

        // 三重校验: EnderDragon + THE_END
        if (!(event.getEntity() instanceof EnderDragon dragon)) return;
        World world = dragon.getWorld();
        if (world.getEnvironment() != World.Environment.THE_END) return;

        final UUID dragonId = dragon.getUniqueId();
        final String worldName = world.getName();

        // ===== 双重防护 (防假死事件污染统计, 关键) =====

        // 防护 1: UUID 幂等 - 同一只龙的死亡只处理一次
        if (processedDragonIds.contains(dragonId)) {
            if (config.isDebug()) {
                plugin.getLogger().info("DragonMiao: 跳过重复龙死亡事件 (uuid=" + dragonId
                        + ", world=" + worldName + ")");
            }
            return;
        }

        // 防护 2: 存活状态校验 - 区分真假死亡 (数据包假死时龙仍存活)
        double health = dragon.getHealth();
        boolean dead = dragon.isDead();
        if (health > 0 || !dead) {
            if (config.isDebug()) {
                plugin.getLogger().info("DragonMiao: 检测到假死事件, 龙仍存活 (health="
                        + health + ", isDead=" + dead + "), 跳过 (world=" + worldName + ")");
            }
            return;
        }

        // 占位标记: 即使后续延迟任务抛异常, 也不会重复计数
        if (!processedDragonIds.add(dragonId)) {
            return;
        }
        cleanupProcessedIdsIfNeeded();

        // 同步阶段捕获 killer (1 tick 后实体可能已移除, getKiller() 返回 null)
        final Player killer = dragon.getKiller();

        // 延迟 1 tick 等原版流程结束
        new BukkitRunnable() {
            @Override
            public void run() {
                try {
                    handleDragonDeath(world, worldName, killer);
                } catch (Throwable t) {
                    plugin.getLogger().log(Level.SEVERE,
                            "DragonMiao: 处理龙死亡事件失败 (world=" + worldName + ")", t);
                }
            }
        }.runTaskLater(plugin, DEATH_DELAY_TICKS);
    }

    /**
     * 清理已处理 UUID 集合, 防止内存无限增长。
     */
    private void cleanupProcessedIdsIfNeeded() {
        if (processedDragonIds.size() > PROCESSED_IDS_LIMIT) {
            processedDragonIds.clear();
            if (config.isDebug()) {
                plugin.getLogger().info("DragonMiao: processedDragonIds 达到上限, 已清空。");
            }
        }
    }

    private void handleDragonDeath(World world, String worldName, Player killer) {
        // 1. 计数 + 构建击杀记录 (蛋编号 = 击杀排名, 前 N 条龙编号 / 其余普通)
        //    计数与记录在同一 batch 中, commitKill 一次写盘 (防崩溃编号空洞);
        //    beginKill 在 try 内, 任何失败 finally commit 都会关闭 batch 不会卡住
        DragonRecord record = null;
        try {
            record = tracker.beginKill(world, killer);
            tracker.saveKilledRecord(record);
        } catch (Throwable t) {
            plugin.getLogger().log(Level.SEVERE,
                    "DragonMiao: 龙死亡数据落库失败 (world=" + worldName + ")", t);
        } finally {
            tracker.commitKill();
        }

        // 2. 广播击杀消息 (在持久化之后; 模板异常不影响数据落库)
        if (record != null) {
            try {
                broadcastManager.broadcastKill(record);
            } catch (Throwable t) {
                plugin.getLogger().log(Level.WARNING,
                        "DragonMiao: 击杀广播失败 (world=" + worldName
                                + ", dragon=" + record.getGlobalIndex() + ")", t);
            }

            if (config.isDebug()) {
                plugin.getLogger().info("DragonMiao: 龙死亡处理完成 (world=" + worldName
                        + ", dragon=" + record.getGlobalIndex() + ", egg=" + record.getEggIndex() + ")");
            }
        }
    }
}