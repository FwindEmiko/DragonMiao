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
import top.miragedge.dragonmiao.manager.EggRegistry;
import top.miragedge.dragonmiao.model.DragonRecord;
import top.miragedge.dragonmiao.model.EggLore;

import java.util.logging.Level;

/**
 * 末影龙死亡事件监听器。
 * <p>
 * 流程:
 * <ol>
 *   <li>过滤 EnderDragon + THE_END 三重校验</li>
 *   <li>同步阶段捕获 killer (避免 1 tick 后实体移除导致 getKiller() 返回 null)</li>
 *   <li>延迟 1 tick 等原版死亡动画结束</li>
 *   <li>调用 Tracker.onDragonKilled 计算记录</li>
 *   <li>调用 EggRegistry.assignEggIndex 分配蛋编号</li>
 *   <li>spawnDragonEgg 在传送门上方掉落龙蛋 (dropItemNaturally 避免方块阻塞)</li>
 *   <li>广播击杀消息 + 音效</li>
 *   <li>saveKilledRecord 持久化</li>
 * </ol>
 * <p>
 * 延迟任务用 try-catch 包裹, 防止异常静默丢失。
 */
public final class DragonDeathListener implements Listener {

    private static final int DEATH_DELAY_TICKS = 1;

    private final Plugin plugin;
    private final DragonMiaoConfig config;
    private final DragonTracker tracker;
    private final EggRegistry eggRegistry;
    private final BroadcastManager broadcastManager;

    public DragonDeathListener(Plugin plugin,
                                DragonMiaoConfig config,
                                DragonTracker tracker,
                                EggRegistry eggRegistry,
                                BroadcastManager broadcastManager) {
        this.plugin = plugin;
        this.config = config;
        this.tracker = tracker;
        this.eggRegistry = eggRegistry;
        this.broadcastManager = broadcastManager;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onEnderDragonDeath(EntityDeathEvent event) {
        if (!config.isEnabled()) return;

        // 三重校验: EnderDragon + THE_END
        if (!(event.getEntity() instanceof EnderDragon dragon)) return;
        World world = dragon.getWorld();
        if (world.getEnvironment() != World.Environment.THE_END) return;

        // 同步阶段捕获 killer (1 tick 后实体可能已移除, getKiller() 返回 null)
        final Player killer = dragon.getKiller();
        final String worldName = world.getName();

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

    private void handleDragonDeath(World world, String worldName, Player killer) {
        // 1. 计算击杀记录
        DragonRecord record = tracker.onDragonKilled(world, killer);

        // 2. 分配龙蛋编号
        int eggIndex = eggRegistry.assignEggIndex(worldName);
        record.setEggIndex(eggIndex);

        // 3. 生成并掉落龙蛋
        spawnDragonEgg(world, record);

        // 4. 广播击杀消息 (首龙特殊处理: 需有首玩家名才走首龙消息)
        if (record.isFirstDragon() && tracker.getFirstPlayerName(worldName) != null) {
            broadcastManager.broadcastFirstDragon(record, tracker.getFirstPlayerName(worldName));
        } else {
            broadcastManager.broadcastKill(record);
        }

        // 5. 持久化记录
        tracker.saveKilledRecord(record);
    }

    /**
     * 在末地传送门上方掉落龙蛋物品 (避免 setBlock 阻塞)。
     * <p>
     * 特殊蛋 (eggIndex &gt;= 1) 仅掉落 1 个 (避免重复编号);
     * 普通蛋可按 drop-amount 配置掉落多个。
     */
    private void spawnDragonEgg(World world, DragonRecord record) {
        Location portalLoc = null;
        var battle = world.getEnderDragonBattle();
        if (battle != null) {
            portalLoc = battle.getEndPortalLocation();
        }
        if (portalLoc == null) {
            // 兜底: 在世界出生点上方
            portalLoc = world.getSpawnLocation();
        }

        Location dropLoc = findEggDropLocation(portalLoc);

        // 特殊蛋: 仅掉落 1 个 (避免编号重复)
        // 普通蛋: 按 drop-amount 配置数量
        boolean isSpecial = record.getEggIndex() >= 1;
        int amount = isSpecial ? 1 : config.getEggDropAmount();
        String eggName = isSpecial ? config.getEggNameJe() : null;
        var egg = EggLore.buildEggItem(record, eggName);

        for (int i = 0; i < amount; i++) {
            world.dropItemNaturally(dropLoc, egg.clone());
        }

        // 粒子特效
        world.spawnParticle(Particle.DRAGON_BREATH, dropLoc, 50, 1.0, 1.0, 1.0, 0.05);

        // 本地音效 + 提示消息
        broadcastManager.broadcastEggDropLocal(dropLoc);
    }

    /**
     * 从传送门中心向上搜索第一个空气方块。
     * <p>
     * drop-offset 语义:
     * <ul>
     *   <li>x/z: 相对方块中心的水平偏移 (0=居中, 正数=向东/南偏移)</li>
     *   <li>y: 从传送门方块开始的向上偏移 (默认 1.0)</li>
     * </ul>
     */
    private Location findEggDropLocation(Location portalCenter) {
        World world = portalCenter.getWorld();
        if (world == null) return portalCenter;

        // 方块中心 + 配置偏移 (配置 0.0 = 居中)
        double baseX = portalCenter.getBlockX() + 0.5 + config.getDropOffsetX();
        double baseZ = portalCenter.getBlockZ() + 0.5 + config.getDropOffsetZ();
        int startY = portalCenter.getBlockY() + (int) Math.floor(config.getDropOffsetY());

        Location search = new Location(world, baseX, startY, baseZ);
        int maxY = world.getMaxHeight();
        for (int y = startY; y < maxY; y++) {
            search.setY(y);
            if (search.getBlock().getType().isAir()) {
                return search;
            }
        }
        // 兜底: 传送门上方 1 格中心
        return new Location(world, baseX, portalCenter.getBlockY() + 1.0, baseZ);
    }
}
