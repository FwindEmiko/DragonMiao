package top.miragedge.dragonmiao.listener;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Item;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import top.miragedge.dragonmiao.config.DragonMiaoConfig;
import top.miragedge.dragonmiao.model.DragonRecord;
import top.miragedge.dragonmiao.model.EggLore;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;

/**
 * 龙蛋全生命周期 PDC 转移监听器。
 * <p>
 * <b>背景</b>: 龙蛋是重力方块, 原版获取方式是"挖下方方块让它落到火把上变物品"。
 * 玩家还可能反复放置-回收。为保证编号 lore 永不丢失, 用 PDC 绑定记录,
 * 在方块↔物品的所有转换路径中主动转移 PDC。
 * <p>
 * <b>转换路径与 PDC 转移</b>:
 * <ol>
 *   <li><b>玩家放置物品→方块</b>: {@link #onPlace} - 物品 PDC → Block PDC</li>
 *   <li><b>玩家直接破坏方块</b>: {@link #onBreak} + {@link #onBlockDropItem}
 *       - Block PDC → 掉落物 PDC (兜底精准采集场景)</li>
 *   <li><b>挖下方方块, 龙蛋下落</b>: {@link #onFallingSpawn}
 *       - Block PDC → FallingBlock 追踪 map, 同时清除方块 PDC</li>
 *   <li><b>FallingBlock 落地变方块</b>: {@link #onFallingLand}
 *       - 追踪 map → 新方块 Block PDC</li>
 *   <li><b>FallingBlock 落到火把变物品</b>: {@link #onFallingLand}
 *       - 若落点非固体, 取消默认行为, 手动生成带 PDC 的物品</li>
 * </ol>
 * <p>
 * <b>防 lore 丢失</b>: 玩家拿到的龙蛋物品永远带 PDC; 放置时 PDC 转到方块,
 * 破坏/下落时 PDC 转回物品。无论反复放置回收多少次, PDC 始终保留,
 * {@link EggLore#applyLoreFromPdc} 可随时从 PDC 重建 lore。
 * <p>
 * <b>防重复编号</b>: PDC 转移是"剪切"语义 (源清除, 目标写入), 同一记录不会
 * 同时存在于方块和物品, 避免复制刷编号。
 */
public final class EggLifecycleListener implements Listener {

    /**
     * FallingBlock 追踪 map 超时 (ms)。
     * <p>
     * 防止异常情况下 FallingBlock 未触发落地事件导致 map 泄漏。
     * 龙蛋下落到落地通常 &lt; 10 秒, 5 分钟超时足够安全。
     */
    private static final long FALLING_TRACK_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(5);

    private final Plugin plugin;
    private final DragonMiaoConfig config;

    /**
     * FallingBlock 实体 UUID → 序列化记录字符串。
     * <p>
     * 龙蛋方块开始下落时记录, 落地 (变方块或变物品) 时消费。
     * 用 String 而非 DragonRecord, 因 FallingBlock 生命周期短, 无需反序列化。
     */
    private final ConcurrentMap<UUID, String> fallingEggs = new ConcurrentHashMap<>();

    /**
     * FallingBlock 生成时间戳, 用于超时清理。
     */
    private final ConcurrentMap<UUID, Long> fallingTimes = new ConcurrentHashMap<>();

    public EggLifecycleListener(Plugin plugin, DragonMiaoConfig config) {
        this.plugin = plugin;
        this.config = config;
    }

    // ===== 路径 1: 玩家放置物品 → 方块 =====

    /**
     * 玩家放置龙蛋物品: 物品 PDC 转移到 Block PDC。
     * <p>
     * 这保证玩家把带编号的龙蛋放下来后, 方块也带编号; 后续破坏/下落能恢复 lore。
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
            plugin.getLogger().info("DragonMiao: 龙蛋放置, PDC 转移到方块 (egg="
                    + record.getEggIndex() + ", loc=" + locKey(block) + ")");
        }
    }

    // ===== 路径 2: 玩家直接破坏方块 (兜底精准采集) =====

    /**
     * 玩家破坏龙蛋方块: 记录方块位置, 供 BlockDropItemEvent 校验。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (block.getType() != Material.DRAGON_EGG) return;
        if (EggLore.fromBlock(block) == null) return;

        // 标记待转移, BlockDropItemEvent 消费
        // 用 block PDC 自身即可, 无需额外集合 (BlockDropItemEvent 会重新读取方块 PDC)
        // 但方块此时可能已被设为 AIR, 所以在 onBreak 先缓存到临时 map
        DragonRecord record = EggLore.fromBlock(block);
        if (record != null) {
            pendingBreakRecords.put(locKey(block), EggLore.serialize(record));
            EggLore.clearBlock(block);
        }
    }

    /**
     * 方块掉落物生成: 从临时缓存恢复 PDC 到掉落物。
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockDropItem(BlockDropItemEvent event) {
        String key = locKey(event.getBlock());
        String serialized = pendingBreakRecords.remove(key);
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
                plugin.getLogger().info("DragonMiao: 龙蛋方块破坏, PDC 转移到掉落物 (egg="
                        + record.getEggIndex() + ")");
            }
        }
    }

    /** 方块破坏时的临时 PDC 缓存 (locKey → 序列化记录), BlockDropItemEvent 消费。 */
    private final ConcurrentMap<String, String> pendingBreakRecords = new ConcurrentHashMap<>();

    // ===== 路径 3: 龙蛋下落 (挖下方方块触发) =====

    /**
     * FallingBlock 生成 (龙蛋方块失去支撑开始下落)。
     * <p>
     * 将 Block PDC 转移到 FallingBlock 追踪 map, 清除方块 PDC (剪切语义, 防重复)。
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

        // 剪切: 方块 PDC → FallingBlock map
        EggLore.clearBlock(source);
        fallingEggs.put(fb.getUniqueId(), EggLore.serialize(record));
        fallingTimes.put(fb.getUniqueId(), System.currentTimeMillis());
        cleanupExpiredFalling();

        if (config.isDebug()) {
            plugin.getLogger().info("DragonMiao: 龙蛋下落, PDC 转移到 FallingBlock (egg="
                    + record.getEggIndex() + ", entity=" + fb.getUniqueId() + ")");
        }
    }

    // ===== 路径 4 & 5: FallingBlock 落地 (变方块 或 落火把变物品) =====

    /**
     * FallingBlock 落地。
     * <p>
     * 两种情况:
     * <ul>
     *   <li>落到固体方块: 原版自动变龙蛋方块, 此处从 map 恢复 PDC 到新方块</li>
     *   <li>落到非固体 (火把/空气等): 原版会 dropItem 生成普通物品,
     *       此处取消默认掉落, 手动生成带 PDC 的物品</li>
     * </ul>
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
            // 路径 4: 落地变方块, 恢复 PDC 到新方块
            // 事件后方块才会真正变成龙蛋, 延迟 1 tick 写入 PDC
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                if (target.getType() == Material.DRAGON_EGG) {
                    EggLore.writeToBlock(target, record);
                    if (config.isDebug()) {
                        plugin.getLogger().info("DragonMiao: 龙蛋落地变方块, PDC 恢复 (egg="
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
                plugin.getLogger().info("DragonMiao: 龙蛋落火把变物品, PDC 写入物品 (egg="
                        + record.getEggIndex() + ", loc=" + locKey(target) + ")");
            }
        }
    }

    // ===== 防御: 玩家右键龙蛋方块 (原版会传送, 不影响 PDC, 无需处理) =====

    /**
     * 右键龙蛋方块触发原版传送 (方块移动)。
     * <p>
     * 原版龙蛋传送是方块位置变化, PDC 绑定在原方块会丢失。此处监控传送,
     * 将 PDC 转移到新位置。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEggTeleport(PlayerInteractEvent event) {
        if (event.getClickedBlock() == null) return;
        if (event.getClickedBlock().getType() != Material.DRAGON_EGG) return;
        // 仅右键触发传送 (左键不传), 且原版传送在事件后异步发生
        // 传送后方块消失并在附近重新生成 - 难以精确追踪, 用延迟扫描兜底
        Block block = event.getClickedBlock();
        DragonRecord record = EggLore.fromBlock(block);
        if (record == null) return;

        // 标记, 延迟 2 tick 后扫描附近新生的龙蛋方块恢复 PDC
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            // 原位置不再是龙蛋 (已传送走)
            if (block.getType() == Material.DRAGON_EGG) return;
            // 搜索附近 16 格内新生的龙蛋方块 (原版传送范围)
            for (int dx = -16; dx <= 16; dx++) {
                for (int dy = -16; dy <= 16; dy++) {
                    for (int dz = -16; dz <= 16; dz++) {
                        Block nearby = block.getRelative(dx, dy, dz);
                        if (nearby.getType() == Material.DRAGON_EGG
                                && EggLore.fromBlock(nearby) == null) {
                            EggLore.writeToBlock(nearby, record);
                            if (config.isDebug()) {
                                plugin.getLogger().info("DragonMiao: 龙蛋传送, PDC 转移到新位置 (egg="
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
