package top.miragedge.dragonmiao.listener;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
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
import top.miragedge.dragonmiao.model.EggLore;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * 末影龙死亡事件监听器 (精简版)。
 * <p>
 * 流程:
 * <ol>
 *   <li>过滤 EnderDragon + THE_END 三重校验</li>
 *   <li>双重幂等防护 (见下)</li>
 *   <li>同步阶段捕获 killer</li>
 *   <li>延迟 1 tick 等原版死亡流程结束</li>
 *   <li>调用 Tracker.onDragonKilled 计数 + 分配蛋编号</li>
 *   <li>在传送门上方掉落带 lore 的龙蛋物品</li>
 *   <li>广播击杀消息 + 音效</li>
 *   <li>saveKilledRecord 持久化</li>
 * </ol>
 * <p>
 * <b>双重防护 (防刷龙蛋, 关键)</b>:
 * 服务器使用自定义数据包修改龙战, 会在龙还活着时定期触发<b>假</b> {@link EntityDeathEvent}
 * (实测约 35 秒一次)。若直接处理, 每次假死都会 assignEggIndex + 掉蛋, 导致刷龙蛋 BUG。
 * <ul>
 *   <li>防护 1 - UUID 幂等: 同一只龙的死亡只处理一次 (防真死时同一 tick 多次事件)</li>
 *   <li>防护 2 - 存活状态校验: 真死 health=0 && isDead=true; 假死龙还活着 health&gt;0
 *       或 isDead=false。此校验在 UUID 标记之前执行, 假死不占 UUID 槽位,
 *       不影响后续真死处理 (无论 UUID 是否变化)</li>
 * </ul>
 * <p>
 * <b>为何不用时间防抖</b>: 假死频率约 35 秒, 真死亡可能落在防抖窗口内被误拦;
 * 且防抖会刷大量 WARN 日志。存活状态校验精确区分真假死亡, 无副作用。
 * <p>
 * 延迟任务用 try-catch 包裹, 防止异常静默丢失。
 */
public final class DragonDeathListener implements Listener {

    /**
     * 延迟 tick 数。延迟 1 tick 等原版死亡流程结束, 确保传送门位置可获取。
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
     * 已处理死亡的龙 UUID 集合, 防止同一只龙多次 EntityDeathEvent 重复掉蛋。
     * <p>
     * 数据包可能在战斗中阶段切换时重复触发 EntityDeathEvent (龙尚未真正死亡),
     * UUID 幂等是最准确的去重手段 - 同一只龙只可能真正死亡一次。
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

        // ===== 双重防护 (防刷龙蛋, 关键) =====

        // 防护 1: UUID 幂等 - 同一只龙的死亡只处理一次 (防真死时同一 tick 多次事件)
        if (processedDragonIds.contains(dragonId)) {
            if (config.isDebug()) {
                plugin.getLogger().info("DragonMiao: 跳过重复龙死亡事件 (uuid=" + dragonId
                        + ", world=" + worldName + ")");
            }
            return;
        }

        // 防护 2: 存活状态校验 - 区分真假死亡
        // 数据包在龙还活着时定期触发假 EntityDeathEvent (约 35 秒一次)。
        // 真死: health=0 且 isDead=true; 假死: 龙还活着 health>0 或 isDead=false。
        // 在 UUID 标记之前执行, 假死不占 UUID 槽位, 不影响后续真死处理 (无论 UUID 是否变化)。
        double health = dragon.getHealth();
        boolean dead = dragon.isDead();
        if (health > 0 || !dead) {
            if (config.isDebug()) {
                plugin.getLogger().info("DragonMiao: 检测到假死事件, 龙仍存活 (health="
                        + health + ", isDead=" + dead + "), 跳过 (world=" + worldName + ")");
            }
            return;
        }

        // 占位标记: 即使后续延迟任务抛异常, 也不会重复掉蛋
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
        // 1. 计数 + 构建击杀记录
        DragonRecord record = tracker.onDragonKilled(world, killer);

        // 2. 分配蛋编号 (前 N 枚带 lore, 其后普通蛋)
        int eggIndex = tracker.assignEggIndex();
        record.setEggIndex(eggIndex);

        // 3. 处理龙蛋方块 (入队待分配, 玩家破坏方块后掉落带 lore 的物品)
        handleEggBlock(world, record);

        // 4. 广播击杀消息
        broadcastManager.broadcastKill(record);

        // 5. 持久化记录
        tracker.saveKilledRecord(record);

        if (config.isDebug()) {
            plugin.getLogger().info("DragonMiao: 龙死亡处理完成 (world=" + worldName
                    + ", dragon=" + record.getGlobalIndex() + ", egg=" + eggIndex + ")");
        }
    }

    /**
     * 处理龙蛋方块。
     * <p>
     * 策略: 优先利用原版/数据包生成的龙蛋方块; 若不存在则主动放置一个。
     * 将记录通过 PDC 绑定到方块 (见 {@link top.miragedge.dragonmiao.listener.EggLifecycleListener}),
     * 玩家通过"挖下方方块让龙蛋落到火把上"获取物品时, PDC 自动转移到物品,
     * 保证编号 lore 不丢失。
     * <p>
     * 首杀原版会自动在祭坛生成方块, 后续击杀不生成 - 主动放置确保每次击杀都有方块。
     */
    private void handleEggBlock(World world, DragonRecord record) {
        Location portalLoc = findPortalLocation(world);
        Block eggBlock = findOrCreateEggBlock(world, portalLoc);

        // PDC 绑定记录到方块 (取代 pending 队列, 更可靠)
        EggLore.writeToBlock(eggBlock, record);

        playEggEffect(world, eggBlock.getLocation().clone().add(0.5, 0.5, 0.5));
        broadcastManager.broadcastEggDropLocal(eggBlock.getLocation().clone().add(0.5, 0.5, 0.5));

        if (config.isDebug()) {
            plugin.getLogger().info("DragonMiao: 龙蛋方块就绪, PDC 已绑定 (world="
                    + record.getWorldName() + ", egg=" + record.getEggIndex()
                    + ", loc=" + eggBlock.getX() + "," + eggBlock.getY() + "," + eggBlock.getZ() + ")");
        }
    }

    /**
     * 查找或创建龙蛋方块。
     * <p>
     * 优先利用已存在的龙蛋方块 (原版首杀或数据包生成); 若不存在, 在传送门中心上方放置一个。
     */
    private Block findOrCreateEggBlock(World world, Location portalCenter) {
        int cx = portalCenter.getBlockX();
        int cz = portalCenter.getBlockZ();
        int baseY = portalCenter.getBlockY();

        // 搜索 1-5 格高度, 优先复用已存在的龙蛋方块
        for (int dy = 1; dy <= 5; dy++) {
            Block block = world.getBlockAt(cx, baseY + dy, cz);
            if (block.getType() == Material.DRAGON_EGG) {
                return block;
            }
        }

        // 不存在: 在传送门正上方第一个空气方块放置龙蛋
        int placeY = baseY + 1;
        for (int dy = 1; dy <= 5; dy++) {
            if (world.getBlockAt(cx, baseY + dy, cz).getType().isAir()) {
                placeY = baseY + dy;
                break;
            }
        }
        Block placeBlock = world.getBlockAt(cx, placeY, cz);
        placeBlock.setType(Material.DRAGON_EGG, false);
        return placeBlock;
    }

    /**
     * 获取末地传送门中心位置。
     */
    private Location findPortalLocation(World world) {
        Location portalLoc = null;
        var battle = world.getEnderDragonBattle();
        if (battle != null) {
            portalLoc = battle.getEndPortalLocation();
        }
        if (portalLoc == null) {
            portalLoc = world.getSpawnLocation();
        }
        return portalLoc;
    }

    /**
     * 播放龙蛋诞生粒子特效。
     * <p>
     * 使用 {@link Particle#PORTAL} (紫色传送门粒子, dataType=Void, 无需 data 参数),
     * 语义契合龙蛋从末地传送门诞生。该粒子在 1.21.5+ Particle 接口化重构后仍为 Void
     * 类型, 兼容所有 Paper/Leaf 版本。
     * <p>
     * <b>为何不使用 DRAGON_BREATH</b>: 服务器使用自定义数据包修改龙战与龙蛋后,
     * DRAGON_BREATH 在该环境下的 dataType 被映射为 Float (需 data 参数), 直接调用
     * spawnParticle 会抛 IllegalArgumentException: missing required data class
     * java.lang.Float, 导致龙死亡处理流程中断。PORTAL 粒子无此问题。
     * <p>
     * try-catch 保护: 若数据包进一步修改粒子映射导致 PORTAL 也失效, 单次粒子失败
     * 不影响龙蛋掉落主流程 (仅记录调试日志)。
     */
    private void playEggEffect(World world, Location location) {
        if (location == null) return;
        try {
            world.spawnParticle(Particle.PORTAL, location, 50, 1.0, 1.0, 1.0, 0.05);
        } catch (Throwable t) {
            if (config.isDebug()) {
                plugin.getLogger().warning("DragonMiao: 龙蛋粒子特效播放失败, 已跳过: "
                        + t.getMessage());
            }
        }
    }
}
