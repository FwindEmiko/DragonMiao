package top.miragedge.dragonmiao.listener;

import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;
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
import java.util.concurrent.ConcurrentMap;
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
 * <b>双重幂等防护 (防刷龙蛋, 关键)</b>:
 * 服务器若使用自定义数据包修改龙战, 可能让 {@link EntityDeathEvent} 在龙未真正死亡时
 * (战斗中阶段切换) 多次触发, 或在短时间内生成多条龙相继"死亡"。若无防护, 每次触发
 * 都会 assignEggIndex + 掉蛋, 导致刷龙蛋 BUG。
 * <ul>
 *   <li>防护 1 - UUID 幂等: 同一只龙的死亡只处理一次 (主防线, 准确率最高)</li>
 *   <li>防护 2 - 世界防抖: 同一世界 60 秒内只处理一次死亡 (防数据包短时间刷多条龙)</li>
 * </ul>
 * <p>
 * 延迟任务用 try-catch 包裹, 防止异常静默丢失。
 */
public final class DragonDeathListener implements Listener {

    /**
     * 延迟 tick 数。延迟 1 tick 等原版死亡流程结束, 确保传送门位置可获取。
     */
    private static final int DEATH_DELAY_TICKS = 1;

    /**
     * 同一世界死亡处理防抖窗口 (ms)。
     * <p>
     * 防止数据包在短时间内生成多条龙相继"死亡"导致刷蛋。
     * 正常连续两次杀龙 (放水晶复活 + 击杀) 间隔远超此值, 不会误拦。
     */
    private static final long DEATH_DEBOUNCE_MS = 60_000L;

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

    /**
     * 每世界最近一次死亡处理时间戳 (ms), 用于世界级防抖。
     */
    private final ConcurrentMap<String, Long> lastDeathProcessTime = new ConcurrentHashMap<>();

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

        // ===== 双重幂等防护 (防刷龙蛋, 关键) =====

        // 防护 1: 同一只龙的死亡只处理一次
        if (processedDragonIds.contains(dragonId)) {
            if (config.isDebug()) {
                plugin.getLogger().info("DragonMiao: 跳过重复龙死亡事件 (uuid=" + dragonId
                        + ", world=" + worldName + ")");
            }
            return;
        }

        // 防护 2: 世界级防抖
        Long lastTime = lastDeathProcessTime.get(worldName);
        long now = System.currentTimeMillis();
        if (lastTime != null && (now - lastTime) < DEATH_DEBOUNCE_MS) {
            plugin.getLogger().warning("DragonMiao: 跳过防抖窗口内的龙死亡事件 (world="
                    + worldName + ", 距上次=" + (now - lastTime) + "ms < " + DEATH_DEBOUNCE_MS
                    + "ms)。可能为数据包在战斗中误触发, 或多龙快速死亡。");
            return;
        }

        // 占位标记: 即使后续延迟任务抛异常, 也不会重复掉蛋
        if (!processedDragonIds.add(dragonId)) {
            return;
        }
        lastDeathProcessTime.put(worldName, now);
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

        // 3. 在传送门上方掉落龙蛋物品 (统一物品掉落, 不处理原版方块)
        dropDragonEgg(world, record);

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
     * 在末地传送门上方掉落龙蛋物品。
     * <p>
     * 统一策略: 无论首杀还是后续击杀, 都主动掉落带 lore 的龙蛋物品。
     * 原版首杀会在祭坛生成龙蛋方块, 此处不依赖也不干涉该方块 (若生成则玩家可另行拾取,
     * 但本插件统计的编号蛋以物品掉落为准)。
     */
    private void dropDragonEgg(World world, DragonRecord record) {
        Location dropLoc = findDropLocation(world);

        boolean isSpecial = record.getEggIndex() >= 1;
        String eggName = isSpecial ? config.getEggNameJe() : null;
        ItemStack egg = EggLore.buildEggItem(record, eggName);
        world.dropItemNaturally(dropLoc, egg);

        playEggEffect(world, dropLoc);
        broadcastManager.broadcastEggDropLocal(dropLoc);

        if (config.isDebug()) {
            plugin.getLogger().info("DragonMiao: 掉落龙蛋物品 (world=" + record.getWorldName()
                    + ", egg=" + record.getEggIndex() + ", special=" + isSpecial + ")");
        }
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

    /**
     * 计算龙蛋物品掉落位置: 末地传送门中心正上方第一个空气方块。
     * <p>
     * 优先使用 DragonBattle 的 EndPortalLocation; 不可用时回退到世界出生点。
     */
    private Location findDropLocation(World world) {
        Location portalLoc = null;
        var battle = world.getEnderDragonBattle();
        if (battle != null) {
            portalLoc = battle.getEndPortalLocation();
        }
        if (portalLoc == null) {
            portalLoc = world.getSpawnLocation();
        }

        int cx = portalLoc.getBlockX();
        int cz = portalLoc.getBlockZ();
        int startY = portalLoc.getBlockY() + 1;
        int maxY = world.getMaxHeight();

        for (int y = startY; y < maxY; y++) {
            if (world.getBlockAt(cx, y, cz).getType().isAir()) {
                return new Location(world, cx + 0.5, y, cz + 0.5);
            }
        }
        // 兜底: 传送门上方 1 格
        return new Location(world, cx + 0.5, portalLoc.getBlockY() + 1.0, cz + 0.5);
    }
}
