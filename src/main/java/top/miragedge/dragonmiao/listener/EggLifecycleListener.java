package top.miragedge.dragonmiao.listener;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.player.PlayerAttemptPickupItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import top.miragedge.dragonmiao.config.DragonMiaoConfig;
import top.miragedge.dragonmiao.manager.DragonTracker;
import top.miragedge.dragonmiao.model.DragonRecord;
import top.miragedge.dragonmiao.model.EggLore;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;

/**
 * 龙蛋生命周期监听器 - v2 (编号 = 击杀者拾取时认领)。
 * <p>
 * <b>核心设计 (v2)</b>: 击杀时本插件完全不碰龙蛋 (由原版/数据包生成),
 * 玩家 (拥有前 N 条龙击杀记录的击杀者) 拾取<b>普通龙蛋物品</b>时,
 * 从 data.yml 认领自己最早一条未认领的编号记录, 并当场把 lore 写入物品。
 * 因此:
 * <ul>
 *   <li>兼容历史玩家: 只要击杀者一摸到龙蛋, 自动变成编号蛋 (认领第一条未认领编号)</li>
 *   <li>同一玩家击杀多条前 N 龙: 拾取几枚蛋就依次认领几个编号 (编号从小到大)</li>
 *   <li>与龙战数据包蛋生成逻辑完全解耦: 无双倍蛋, 编号直接在物品上生效</li>
 * </ul>
 * <b>已编号蛋的耐久性</b>: 编号写在物品 PDC + lore 上; 玩家放置→破坏/下落→再拾取时,
 * 通过下方 5 条转换路径主动转移 PDC, 保证编号永不丢失:
 * <ol>
 *   <li>放置物品→方块: {@link #onPlace} - 物品 PDC → Block 内存绑定</li>
 *   <li>破坏方块: {@link #onBreak} + {@link #onBlockDropItem} - 绑定 → 掉落物 PDC</li>
 *   <li>挖下方方块, 龙蛋下落: {@link #onFallingSpawn} - 绑定 → FallingBlock 追踪 map</li>
 *   <li>FallingBlock 落地变方块: {@link #onFallingLand} - 恢复绑定到新方块</li>
 *   <li>FallingBlock 落火把变物品: {@link #onFallingLand} - 生成带 PDC 的物品</li>
 * </ol>
 * <b>普通未编号蛋完全不受影响</b> (无绑定即跳过), 这是 v2 相比旧版的最大简化:
 * 只有存在编号绑定的蛋才走 PDC 转移逻辑。
 */
public final class EggLifecycleListener implements Listener {

    /**
     * FallingBlock 追踪 map 超时 (ms)。龙蛋下落到落地通常 &lt; 10 秒, 5 分钟足够安全。
     */
    private static final long FALLING_TRACK_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(5);

    private final Plugin plugin;
    private final DragonMiaoConfig config;
    private final DragonTracker tracker;

    /**
     * FallingBlock 实体 UUID → 序列化记录字符串 (下落中的编号蛋)。
     */
    private final ConcurrentMap<UUID, String> fallingEggs = new ConcurrentHashMap<>();

    /**
     * FallingBlock 生成时间戳, 用于超时清理。
     */
    private final ConcurrentMap<UUID, Long> fallingTimes = new ConcurrentHashMap<>();

    /**
     * 方块被破坏时的临时绑定缓存 (locKey → 序列化记录), BlockDropItemEvent 消费。
     */
    private final ConcurrentMap<String, String> pendingBreakRecords = new ConcurrentHashMap<>();

    public EggLifecycleListener(Plugin plugin, DragonMiaoConfig config, DragonTracker tracker) {
        this.plugin = plugin;
        this.config = config;
        this.tracker = tracker;
    }

    // ===== 核心: 击杀者拾取龙蛋 → 认领编号 =====

    /**
     * 玩家拾取龙蛋物品时, 若该玩家有未认领的编号记录, 则认领最早的编号并写入 lore。
     * <p>
     * 实现: 取消原拾取 (移除 Item 实体), 将编号蛋直接放入玩家背包 (addItem 自动合并/处理满包),
     * 保证拾取动画/合并逻辑不会丢失物品数据组件。
     * 已编号蛋 (带 PDC) 直接跳过, 不会重复消费认领次数。
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerPickupEgg(PlayerAttemptPickupItemEvent event) {
        Item item = event.getItem();
        ItemStack stack = item.getItemStack();
        if (stack.getType() != Material.DRAGON_EGG) return;

        // 已编号蛋 (带 PDC) 不需要再次认领
        if (EggLore.fromItem(stack) != null) return;

        // 查找该玩家最早一条未认领的编号记录 (仅击杀者本人可认领自己的编号)
        DragonRecord claim = tracker.findClaimableRecordFor(event.getPlayer());
        if (claim == null) return;

        tracker.claimEgg(claim);

        // 取消原拾取, 直接发放编号蛋
        event.setCancelled(true);
        item.remove();

        ItemStack numbered = EggLore.buildEggItem(claim, config.getEggNameJe());
        Player player = event.getPlayer();
        Map<Integer, ItemStack> overflow = player.getInventory().addItem(numbered);
        if (!overflow.isEmpty()) {
            for (ItemStack remain : overflow.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), remain);
            }
        }

        Sound sound = config.getEggDropSound();
        if (sound != null) {
            player.playSound(player.getLocation(), sound,
                    config.getEggDropSoundVolume(), config.getEggDropSoundPitch());
        }

        if (config.isDebug()) {
            plugin.getLogger().info("DragonMiao: 玩家 " + player.getName()
                    + " 拾取龙蛋, 认领编号 #" + claim.getEggIndex()
                    + " (第 " + claim.getGlobalIndex() + " 条龙)");
        }
    }

    // ===== 路径 1: 玩家放置物品 → 方块 =====

    /**
     * 玩家放置编号蛋物品: 物品 PDC → Block 内存绑定。
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        if (block.getType() != Material.DRAGON_EGG) return;

        ItemStack item = event.getItemInHand();
        DragonRecord record = EggLore.fromItem(item);
        if (record == null) return;

        EggLore.writeToBlock(block, record);

        if (config.isDebug()) {
            plugin.getLogger().info("DragonMiao: 编号蛋放置, 绑定转移到方块 (egg="
                    + record.getEggIndex() + ", loc=" + locKey(block) + ")");
        }
    }

    // ===== 路径 2: 玩家直接破坏方块 (兜底) =====

    /**
     * 玩家破坏编号蛋方块: 缓存绑定, BlockDropItemEvent 恢复。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (block.getType() != Material.DRAGON_EGG) return;

        DragonRecord record = EggLore.fromBlock(block);
        if (record == null) return;

        pendingBreakRecords.put(locKey(block), EggLore.serialize(record));
        EggLore.clearBlock(block);
    }

    /**
     * 方块掉落物生成: 从缓存恢复 PDC 到掉落物。
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockDropItem(BlockDropItemEvent event) {
        String serialized = pendingBreakRecords.remove(locKey(event.getBlock()));
        if (serialized == null) return;

        DragonRecord record = EggLore.deserialize(serialized);
        if (record == null) return;

        for (Item item : event.getItems()) {
            ItemStack stack = item.getItemStack();
            if (stack.getType() != Material.DRAGON_EGG) continue;
            ItemStack decorated = EggLore.buildEggItem(record,
                    record.getEggIndex() >= 1 ? config.getEggNameJe() : null);
            item.setItemStack(decorated);

            if (config.isDebug()) {
                plugin.getLogger().info("DragonMiao: 编号蛋方块破坏, 绑定转移到掉落物 (egg="
                        + record.getEggIndex() + ")");
            }
        }
    }

    // ===== 路径 3: 龙蛋下落 (挖下方方块触发) =====

    /**
     * FallingBlock 生成 (编号蛋失去支撑开始下落): 方块绑定 → FallingBlock 追踪 map。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFallingSpawn(EntitySpawnEvent event) {
        if (!(event.getEntity() instanceof FallingBlock fb)) return;
        if (fb.getBlockData().getMaterial() != Material.DRAGON_EGG) return;

        Block source = fb.getSourceLoc() != null
                ? fb.getSourceLoc().getBlock() : null;
        if (source == null) return;

        DragonRecord record = EggLore.fromBlock(source);
        if (record == null) return;

        // 剪切: 方块绑定 → FallingBlock map
        EggLore.clearBlock(source);
        fallingEggs.put(fb.getUniqueId(), EggLore.serialize(record));
        fallingTimes.put(fb.getUniqueId(), System.currentTimeMillis());
        cleanupExpiredFalling();

        if (config.isDebug()) {
            plugin.getLogger().info("DragonMiao: 编号蛋下落, 绑定转移到 FallingBlock (egg="
                    + record.getEggIndex() + ", entity=" + fb.getUniqueId() + ")");
        }
    }

    // ===== 路径 4 & 5: FallingBlock 落地 =====

    /**
     * FallingBlock 落地: 变方块 → 恢复绑定; 落非固体 (火把) → 手动生成带 PDC 物品。
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFallingLand(EntityChangeBlockEvent event) {
        if (!(event.getEntity() instanceof FallingBlock fb)) return;
        if (fb.getBlockData().getMaterial() != Material.DRAGON_EGG) return;

        String serialized = fallingEggs.remove(fb.getUniqueId());
        fallingTimes.remove(fb.getUniqueId());
        if (serialized == null) return;

        DragonRecord record = EggLore.deserialize(serialized);
        if (record == null) return;

        Block target = event.getBlock();
        Material toType = event.getTo();

        if (toType == Material.DRAGON_EGG) {
            // 路径 4: 落地变方块, 事件后方块才真正变成龙蛋, 延迟 1 tick 写入绑定
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                if (target.getType() == Material.DRAGON_EGG) {
                    EggLore.writeToBlock(target, record);
                    if (config.isDebug()) {
                        plugin.getLogger().info("DragonMiao: 编号蛋落地变方块, 绑定恢复 (egg="
                                + record.getEggIndex() + ", loc=" + locKey(target) + ")");
                    }
                }
            }, 1L);
        } else {
            // 路径 5: 落到非固体 (火把等), 取消默认掉落, 手动生成带 PDC 物品
            event.setCancelled(true);
            fb.remove();
            Location dropLoc = target.getLocation().clone().add(0.5, 0.5, 0.5);
            ItemStack egg = EggLore.buildEggItem(record,
                    record.getEggIndex() >= 1 ? config.getEggNameJe() : null);
            target.getWorld().dropItem(dropLoc, egg);

            if (config.isDebug()) {
                plugin.getLogger().info("DragonMiao: 编号蛋落火把变物品, 绑定写入物品 (egg="
                        + record.getEggIndex() + ", loc=" + locKey(target) + ")");
            }
        }
    }

    // ===== 防御: 右键编号蛋方块 (原版传送) =====

    /**
     * 右键龙蛋方块触发原版传送 (方块位置变化, 内存绑定在原位置会失效)。
     * 延迟扫描附近新出生的龙蛋方块, 恢复绑定。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEggTeleport(PlayerInteractEvent event) {
        if (event.getClickedBlock() == null) return;
        if (event.getClickedBlock().getType() != Material.DRAGON_EGG) return;

        Block block = event.getClickedBlock();
        DragonRecord record = EggLore.fromBlock(block);
        if (record == null) return;

        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            // 原位置不再是龙蛋 (已传送走), 搜索附近 16 格内新生龙蛋方块
            if (block.getType() == Material.DRAGON_EGG) return;
            for (int dx = -16; dx <= 16; dx++) {
                for (int dy = -16; dy <= 16; dy++) {
                    for (int dz = -16; dz <= 16; dz++) {
                        Block nearby = block.getRelative(dx, dy, dz);
                        if (nearby.getType() == Material.DRAGON_EGG
                                && EggLore.fromBlock(nearby) == null) {
                            EggLore.writeToBlock(nearby, record);
                            if (config.isDebug()) {
                                plugin.getLogger().info("DragonMiao: 编号蛋传送, 绑定转移到新位置 (egg="
                                        + record.getEggIndex() + ", loc=" + locKey(nearby) + ")");
                            }
                            return;
                        }
                    }
                }
            }
        }, 2L);
    }

    // ===== 工具 =====

    private void cleanupExpiredFalling() {
        long now = System.currentTimeMillis();
        for (var entry : fallingTimes.entrySet()) {
            if (now - entry.getValue() > FALLING_TRACK_TIMEOUT_MS) {
                fallingEggs.remove(entry.getKey());
                fallingTimes.remove(entry.getKey());
            }
        }
    }

    private static String locKey(Block block) {
        return block.getWorld().getName() + ":"
                + block.getX() + ":" + block.getY() + ":" + block.getZ();
    }
}