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
 *   <li>延迟 1 tick 等原版死亡流程结束</li>
 *   <li>调用 Tracker.onDragonKilled 计算记录</li>
 *   <li>调用 EggRegistry.assignEggIndex 分配蛋编号</li>
 *   <li>混合策略处理龙蛋 (见下)</li>
 *   <li>广播击杀消息 + 音效</li>
 *   <li>saveKilledRecord 持久化</li>
 * </ol>
 * <p>
 * <b>混合策略 (关键)</b>:
 * 原版 Minecraft 只在<b>首次击杀</b>末影龙时在祭坛顶部生成龙蛋方块,
 * 后续复活后再击杀<b>不会</b>再次生成方块。
 * 因此:
 * <ul>
 *   <li>检测到原版方块 (首次击杀): 保留方块不动, 记录入待分配队列,
 *       玩家捡起物品时由 {@link EggPickupListener} 加 lore (保留原版传送行为)</li>
 *   <li>未检测到方块 (后续击杀): 原版不生成, 主动掉落带 lore 的龙蛋物品</li>
 * </ul>
 * <p>
 * 延迟任务用 try-catch 包裹, 防止异常静默丢失。
 */
public final class DragonDeathListener implements Listener {

    /**
     * 延迟 tick 数。
     * <p>
     * 原版龙蛋方块在 EnderDragon.die() 后续逻辑中同步生成 (同 tick)。
     * EntityDeathEvent 在 die() 中触发, 此时方块尚未生成。
     * 延迟 1 tick 确保方块已存在, 以便准确检测。
     */
    private static final int DEATH_DELAY_TICKS = 1;

    /**
     * 搜索原版龙蛋方块的高度范围 (从传送门中心向上)。
     */
    private static final int EGG_SEARCH_HEIGHT = 4;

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

        // 延迟 1 tick 等原版流程结束 (首次击杀时方块在此期间生成)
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

        // 3. 混合策略处理龙蛋
        handleEgg(world, record);

        // 4. 广播击杀消息 (首龙特殊处理: firstPlayerName 为 null 时用 "???")
        if (record.isFirstDragon()) {
            String firstName = tracker.getFirstPlayerName(worldName);
            broadcastManager.broadcastFirstDragon(record, firstName);
        } else {
            broadcastManager.broadcastKill(record);
        }

        // 5. 持久化记录
        tracker.saveKilledRecord(record);
    }

    /**
     * 混合策略处理龙蛋。
     * <p>
     * 原版只在首次击杀时生成龙蛋方块, 后续击杀不生成。
     * <ul>
     *   <li>检测到原版方块 (首次): 保留方块不动, 记录入待分配队列,
     *       玩家捡起时由 EggPickupListener 加 lore</li>
     *   <li>未检测到方块 (后续): 主动掉落带 lore 的龙蛋物品</li>
     * </ul>
     */
    private void handleEgg(World world, DragonRecord record) {
        Location portalLoc = null;
        var battle = world.getEnderDragonBattle();
        if (battle != null) {
            portalLoc = battle.getEndPortalLocation();
        }
        if (portalLoc == null) {
            portalLoc = world.getSpawnLocation();
        }

        // 搜索原版生成的龙蛋方块 (仅首次击杀时存在)
        Location eggBlockLoc = findDragonEggBlock(world, portalLoc);

        if (eggBlockLoc != null) {
            // 首次击杀: 保留原版方块, 记录入队
            // 玩家挖祭坛龙蛋捡起时, EggPickupListener 弹出编号并加 lore
            tracker.pushPendingEgg(record);

            // 特效中心: 方块中心
            Location effectLoc = eggBlockLoc.clone().add(0.5, 0.5, 0.5);
            world.spawnParticle(Particle.DRAGON_BREATH, effectLoc, 50, 1.0, 1.0, 1.0, 0.05);
            broadcastManager.broadcastEggDropLocal(effectLoc);
        } else {
            // 后续击杀: 原版不生成方块, 主动掉落带 lore 的龙蛋物品
            // 龙蛋已带 lore, 玩家捡起时无需再处理 (区别于首龙方块场景)
            Location dropLoc = findDropLocation(portalLoc);
            boolean isSpecial = record.getEggIndex() >= 1;
            String eggName = isSpecial ? config.getEggNameJe() : null;
            ItemStack egg = EggLore.buildEggItem(record, eggName);
            world.dropItemNaturally(dropLoc, egg);

            world.spawnParticle(Particle.DRAGON_BREATH, dropLoc, 50, 1.0, 1.0, 1.0, 0.05);
            broadcastManager.broadcastEggDropLocal(dropLoc);
        }
    }

    /**
     * 搜索传送门中心上方的龙蛋方块。
     * <p>
     * 原版龙蛋生成在传送门中心方块正上方 (y+1), 搜索 0-3 格高度容错。
     */
    private Location findDragonEggBlock(World world, Location portalCenter) {
        int cx = portalCenter.getBlockX();
        int cz = portalCenter.getBlockZ();
        int baseY = portalCenter.getBlockY();
        for (int dy = 0; dy <= EGG_SEARCH_HEIGHT; dy++) {
            Block block = world.getBlockAt(cx, baseY + dy, cz);
            if (block.getType() == Material.DRAGON_EGG) {
                return block.getLocation();
            }
        }
        return null;
    }

    /**
     * 计算龙蛋物品掉落位置 (后续击杀时使用)。
     * <p>
     * drop-offset 语义:
     * <ul>
     *   <li>x/z: 相对方块中心的水平偏移 (0=居中, 正数=向东/南偏移)</li>
     *   <li>y: 从传送门方块开始的向上偏移 (默认 1.0)</li>
     * </ul>
     */
    private Location findDropLocation(Location portalCenter) {
        World world = portalCenter.getWorld();
        if (world == null) return portalCenter;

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
        return new Location(world, baseX, portalCenter.getBlockY() + 1.0, baseZ);
    }
}
