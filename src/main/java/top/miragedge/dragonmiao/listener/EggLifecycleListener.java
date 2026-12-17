package top.miragedge.dragonmiao.listener;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerAttemptPickupItemEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import top.miragedge.dragonmiao.config.DragonMiaoConfig;
import top.miragedge.dragonmiao.manager.DragonTracker;
import top.miragedge.dragonmiao.model.DragonRecord;
import top.miragedge.dragonmiao.model.EggLore;

import java.util.List;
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
 * <ul>
 *   <li>兼容历史玩家: 击杀者一摸到龙蛋自动变成编号蛋</li>
 *   <li>同一玩家击杀多条前 N 龙: 拾取几枚蛋依次认领几个编号 (编号从小到大)</li>
 *   <li>与龙战数据包蛋生成逻辑完全解耦: 无双倍蛋, 编号直接在物品上生效</li>
 * </ul>
 * <b>已编号蛋的耐久性</b>: 编号写在物品 PDC + lore 上; 方块↔物品的所有转换路径
 * (放置/破坏/下落落地/落火把/传送/活塞/爆炸) 均主动转移绑定, 保证编号不丢失:
 * <ol>
 *   <li>放置 → 方块: {@link #onPlace} - 物品 PDC → Block 内存绑定</li>
 *   <li>玩家破坏 → 掉落: {@link #onBreak} + {@link #onBlockDropItem}</li>
 *   <li>爆炸破坏 → 掉落: {@link #onExplodeBlock} / {@link #onExplodeEntity} + {@link #onItemSpawn}</li>
 *   <li>挖下方方块下落: {@link #onFallingSpawn} - 绑定 → FallingBlock 追踪</li>
 *   <li>落地变方块: {@link #onFallingLand} - 恢复绑定</li>
 *   <li>落火把变物品: {@link #onFallingRemove} - 生成带 PDC 的物品
 *       (Paper 落非固体不触发 EntityChangeBlockEvent, 故改为 setDropItem(false) +
 *       EntityRemoveEvent 手动掉落)</li>
 *   <li>活塞推动/拉回: {@link #onPistonMove} - 绑定迁移到新位置</li>
 *   <li>右键传送: {@link #onEggTeleport} - 旧绑定清除 + 就近恢复</li>
 * </ol>
 * <b>普通未编号蛋不受任何影响</b> (无绑定即跳过)。
 */
public final class EggLifecycleListener implements Listener {

    /** FallingBlock 追踪超时 (ms)。 */
    private static final long FALLING_TRACK_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(5);

    /** 破坏缓存 (pending) 超时 (ms), 防 BlockDropItemEvent/Item 生成被取消时滞留。 */
    private static final long PENDING_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(5);

    /** pending 条目可被消费的时限 (ms): 爆炸/破坏后掉落物应立即使生成, 超过视为滞留丢弃。 */
    private static final long PENDING_CONSUME_MS = 30_000L;

    private final Plugin plugin;
    private final DragonMiaoConfig config;
    private final DragonTracker tracker;

    /** FallingBlock 实体 UUID → 序列化记录 (下落中的编号蛋)。 */
    private final ConcurrentMap<UUID, String> fallingEggs = new ConcurrentHashMap<>();

    /** FallingBlock 生成时间戳。 */
    private final ConcurrentMap<UUID, Long> fallingTimes = new ConcurrentHashMap<>();

    /** 方块位置 → 待恢复的掉落 (序列化 + 时间戳), 由 BlockDropItemEvent / Item 生成消费。 */
    private final ConcurrentMap<String, PendingDrop> pendingBreakRecords = new ConcurrentHashMap<>();

    public EggLifecycleListener(Plugin plugin, DragonMiaoConfig config, DragonTracker tracker) {
        this.plugin = plugin;
        this.config = config;
        this.tracker = tracker;
    }

    // ===== 核心: 击杀者拾取龙蛋 → 认领编号 =====

    /**
     * 玩家拾取普通龙蛋物品时, 若有未认领编号记录则认领最早一条并写入 lore。
     * <p>
     * 顺序: 先构建编号蛋 (失败则不认领、原蛋保留) → 再认领 → 取消原拾取并发放入背包。
     * 堆叠 &gt; 1 时保留其余普通蛋 (addItem 进背包, 满则原地掉落)。
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerPickupEgg(PlayerAttemptPickupItemEvent event) {
        if (!config.isEnabled()) return;

        Item item = event.getItem();
        ItemStack stack = item.getItemStack();
        if (stack.getType() != Material.DRAGON_EGG) return;

        // 已编号蛋 (带 PDC) 不再重复认领
        if (EggLore.fromItem(stack) != null) return;

        // 查找该玩家最早一条未认领的编号记录 (仅击杀者本人可认领自己的编号)
        DragonRecord claim = tracker.findClaimableRecordFor(event.getPlayer());
        if (claim == null) return;

        // 先构建: 配置非法时失败也不丢蛋、不消耗认领
        ItemStack numbered;
        try {
            numbered = EggLore.buildEggItem(claim, config.getEggNameJe());
        } catch (Throwable t) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "DragonMiao: 构建编号蛋失败, 已跳过本次认领 (egg=" + claim.getEggIndex() + ")", t);
            return;
        }

        Player player = event.getPlayer();

        // 认领持久化失败则放弃本次拾取 (不取消、不发蛋, 蛋保持普通可再认领)
        try {
            tracker.claimEgg(claim);
        } catch (Throwable t) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "DragonMiao: 认领编号持久化失败, 跳过本次认领 (egg=" + claim.getEggIndex() + ")", t);
            return;
        }

        event.setCancelled(true);
        item.remove();

        // 堆叠 > 1: 其余 N-1 个普通蛋保留 (进背包, 满则原地掉落)
        int total = stack.getAmount();
        if (total > 1) {
            ItemStack rest = stack.clone();
            rest.setAmount(total - 1);
            Map<Integer, ItemStack> overflowRest = player.getInventory().addItem(rest);
            for (ItemStack remain : overflowRest.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), remain);
            }
        }

        // 发放编号蛋
        Map<Integer, ItemStack> overflow = player.getInventory().addItem(numbered);
        for (ItemStack remain : overflow.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), remain);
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

    // ===== 丢弃保护: 编号蛋不离手 (防末地数据包重写掉落物组件) =====

    /**
     * 拦截 Q / Ctrl+Q 丢弃编号蛋。
     * <p>
     * 背景: MiragEdge 末地数据包 (Stellarity + StellarityOptimizer) 会扫描龙蛋掉落物实体,
     * 用 data merge 整体替换物品组件 (PDC 被清空) 并打上发光无敌标签, 导致编号标识丢失。
     * 取消丢弃事件 → 掉落物实体不产生 → 数据包无从替换 → 编号保留。
     * 普通蛋不受影响 (数据包对普通蛋的行为保持不变)。
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerDropEgg(PlayerDropItemEvent event) {
        if (!config.isEnabled()) return;
        ItemStack stack = event.getItemDrop().getItemStack();
        if (stack.getType() != Material.DRAGON_EGG) return;
        if (EggLore.fromItem(stack) == null) return; // 仅编号蛋

        event.setCancelled(true);
        if (config.isDebug()) {
            plugin.getLogger().info("DragonMiao: 拦截编号蛋丢弃 (player="
                    + event.getPlayer().getName() + ", egg="
                    + EggLore.fromItem(stack).getEggIndex() + ")");
        }
    }

    /**
     * 拦截「点击窗口外」丢弃光标上的编号蛋 (InventoryClickEvent slot=-999)。
     * 该路径不触发 PlayerDropItemEvent, 需单独处理。
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryOutsideClickEgg(InventoryClickEvent event) {
        if (!config.isEnabled()) return;
        if (event.getSlot() != -999) return; // -999 = 点击窗口外
        ItemStack cursor = event.getCursor();
        if (cursor == null || cursor.getType() != Material.DRAGON_EGG) return;
        if (EggLore.fromItem(cursor) == null) return;

        event.setCancelled(true);
        if (config.isDebug()) {
            plugin.getLogger().info("DragonMiao: 拦截编号蛋窗口外丢弃 (player="
                    + event.getWhoClicked().getName() + ")");
        }
    }

    // ===== 路径 1: 玩家放置物品 → 方块 =====

    /**
     * 玩家放置编号蛋物品: 物品 PDC → Block 内存绑定。
     * <p>
     * 使用 MONITOR: 放置已被其它插件取消时不写入绑定 (消除虚假绑定误标)。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (!config.isEnabled()) return;

        Block block = event.getBlockPlaced();
        if (block.getType() != Material.DRAGON_EGG) return;

        ItemStack item = event.getItemInHand();
        DragonRecord record = EggLore.fromItem(item);
        if (record == null) {
            // 放置的是普通蛋: 兜底清除该位置可能残留的旧绑定
            // (编号蛋被 setblock/WorldEdit 等未覆盖路径移除后绑定会滞留)
            EggLore.clearBlock(block);
            return;
        }

        EggLore.writeToBlock(block, record);

        if (config.isDebug()) {
            plugin.getLogger().info("DragonMiao: 编号蛋放置, 绑定转移到方块 (egg="
                    + record.getEggIndex() + ", loc=" + locKey(block) + ")");
        }
    }

    // ===== 路径 2: 玩家直接破坏方块 (兜底) =====

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (!config.isEnabled()) return;

        Block block = event.getBlock();
        if (block.getType() != Material.DRAGON_EGG) return;

        DragonRecord record = EggLore.fromBlock(block);
        if (record == null) return;

        pendingBreakRecords.put(locKey(block), new PendingDrop(EggLore.serialize(record)));
        EggLore.clearBlock(block);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockDropItem(BlockDropItemEvent event) {
        if (!config.isEnabled()) return;

        PendingDrop pending = pendingBreakRecords.remove(locKey(event.getBlock()));
        if (pending == null) return;
        if (System.currentTimeMillis() - pending.time > PENDING_CONSUME_MS) return;

        DragonRecord record = EggLore.deserialize(pending.serial);
        if (record == null) return;

        for (Item item : event.getItems()) {
            ItemStack stack = item.getItemStack();
            if (stack.getType() != Material.DRAGON_EGG) continue;
            item.setItemStack(EggLore.buildEggItem(record, config.getEggNameJe()));
            if (config.isDebug()) {
                plugin.getLogger().info("DragonMiao: 编号蛋方块破坏, 绑定转移到掉落物 (egg="
                        + record.getEggIndex() + ")");
            }
        }
    }

    // ===== 路径 3: 爆炸破坏 =====

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplodeBlock(BlockExplodeEvent event) {
        if (!config.isEnabled()) return;
        handleExplosion(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplodeEntity(EntityExplodeEvent event) {
        if (!config.isEnabled()) return;
        handleExplosion(event.blockList());
    }

    /** 爆炸方块列表中的编号蛋 → 放入待恢复缓存 (由生成掉落物的 Item 实体消费, yield&lt;1 无掉落则超时清理)。 */
    private void handleExplosion(List<Block> blocks) {
        for (Block block : blocks) {
            if (block.getType() != Material.DRAGON_EGG) continue;
            DragonRecord record = EggLore.fromBlock(block);
            if (record == null) continue;
            pendingBreakRecords.put(locKey(block), new PendingDrop(EggLore.serialize(record)));
            EggLore.clearBlock(block);
        }
    }

    // ===== 路径 3b: 破坏掉落物 Item 实体生成 (爆炸路径的恢复点) =====

    /**
     * 无 PDC 的龙蛋 Item 实体生成时, 若命中待恢复缓存则补写编号 (爆炸掉落场景)。
     * 玩家破坏路径由 BlockDropItemEvent 先行消费, 此处不会重复处理。
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onItemSpawn(EntitySpawnEvent event) {
        if (!config.isEnabled()) return;
        if (!(event.getEntity() instanceof Item item)) return;
        if (item.getItemStack().getType() != Material.DRAGON_EGG) return;
        if (EggLore.fromItem(item.getItemStack()) != null) return;

        PendingDrop pending = pendingBreakRecords.remove(locKey(item.getLocation().getBlock()));
        if (pending == null) return;
        if (System.currentTimeMillis() - pending.time > PENDING_CONSUME_MS) return;

        DragonRecord record = EggLore.deserialize(pending.serial);
        if (record == null) return;

        item.setItemStack(EggLore.buildEggItem(record, config.getEggNameJe()));
        item.setUnlimitedLifetime(true);
        if (config.isDebug()) {
            plugin.getLogger().info("DragonMiao: 爆炸掉的编号蛋以物品恢复, 绑定补写 (egg="
                    + record.getEggIndex() + ")");
        }
    }

    // ===== 路径 4: 龙蛋下落 (挖下方方块触发) =====

    /**
     * FallingBlock 生成: 方块绑定 → FallingBlock 追踪 map。
     * setDropItem(false) 阻止原版在落非固体时直接生成无 PDC 的普通蛋,
     * 改由 {@link #onFallingRemove} 生成带 PDC 的物品。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFallingSpawn(EntitySpawnEvent event) {
        if (!config.isEnabled()) return;
        if (!(event.getEntity() instanceof FallingBlock fb)) return;
        if (fb.getBlockData().getMaterial() != Material.DRAGON_EGG) return;

        Block source = fb.getSourceLoc() != null ? fb.getSourceLoc().getBlock() : null;
        if (source == null) return;

        DragonRecord record = EggLore.fromBlock(source);
        if (record == null) return;

        // 剪切: 方块绑定 → FallingBlock map; 阻止原版普通蛋掉落
        EggLore.clearBlock(source);
        fb.setDropItem(false);
        fallingEggs.put(fb.getUniqueId(), EggLore.serialize(record));
        fallingTimes.put(fb.getUniqueId(), System.currentTimeMillis());
        cleanupExpiredFalling();

        if (config.isDebug()) {
            plugin.getLogger().info("DragonMiao: 编号蛋下落, 绑定转移到 FallingBlock (egg="
                    + record.getEggIndex() + ", entity=" + fb.getUniqueId() + ")");
        }
    }

    // ===== 路径 5: FallingBlock 落地 (变方块 或 被 discard 变物品) =====

    /**
     * FallingBlock 落地变方块: 恢复绑定到新方块 (延迟 1 tick, 待方块真正变更)。
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFallingLand(EntityChangeBlockEvent event) {
        if (!config.isEnabled()) return;
        if (!(event.getEntity() instanceof FallingBlock fb)) return;
        if (fb.getBlockData().getMaterial() != Material.DRAGON_EGG) return;

        String serialized = fallingEggs.remove(fb.getUniqueId());
        fallingTimes.remove(fb.getUniqueId());
        if (serialized == null) return;

        DragonRecord record = EggLore.deserialize(serialized);
        if (record == null) return;

        Block target = event.getBlock();
        if (event.getTo() == Material.DRAGON_EGG) {
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                if (target.getType() == Material.DRAGON_EGG) {
                    EggLore.writeToBlock(target, record);
                    if (config.isDebug()) {
                        plugin.getLogger().info("DragonMiao: 编号蛋落地变方块, 绑定恢复 (egg="
                                + record.getEggIndex() + ", loc=" + locKey(target) + ")");
                    }
                }
            }, 1L);
        } else if (event.getTo() == Material.AIR) {
            // 落非固体 (火把等): Paper 在此处 discard FallingBlock 并原生生成物品,
            // 不触发本事件; 实际走 onFallingRemove。此处防御性处理直接掉落带 PDC 物品。
            event.setCancelled(true);
            fb.remove();
            dropBoundItem(fb.getLocation(), record, "落非固体变物品");
        }
        // 其它落点 (流体等) 绑定滞留, 由 cleanup 清理
    }

    /**
     * FallingBlock 被 discard (落非固体路径): 手动掉落带 PDC 的物品。
     * (EntityChangeBlockEvent 落成方块已先行消费 fallingEggs, 二者互斥。)
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onFallingRemove(EntityRemoveEvent event) {
        if (!config.isEnabled()) return;
        if (event.getCause() != EntityRemoveEvent.Cause.DISCARD) return;
        if (!(event.getEntity() instanceof FallingBlock fb)) return;
        if (fb.getBlockData().getMaterial() != Material.DRAGON_EGG) return;

        String serialized = fallingEggs.remove(fb.getUniqueId());
        fallingTimes.remove(fb.getUniqueId());
        if (serialized == null) return;

        DragonRecord record = EggLore.deserialize(serialized);
        if (record == null) return;

        dropBoundItem(fb.getLocation(), record, "落火把/非固体变物品");
    }

    /**
     * 在指定位置生成带 PDC + lore 的编号蛋物品。
     * <p>
     * setUnlimitedLifetime(true): 末地数据包对编号蛋掉落物不再执行 boss_drop 保护
     * (见 onPlayerDropEgg 注释), 编号蛋掉落物需自行防消失。
     */
    private void dropBoundItem(Location location, DragonRecord record, String why) {
        Location dropLoc = location.clone().add(0.5, 0.5, 0.5);
        Item item = location.getWorld().dropItem(dropLoc,
                EggLore.buildEggItem(record, config.getEggNameJe()));
        item.setUnlimitedLifetime(true);
        if (config.isDebug()) {
            plugin.getLogger().info("DragonMiao: 编号蛋" + why + ", 绑定写入物品 (egg="
                    + record.getEggIndex() + ")");
        }
    }

    // ===== 路径 6: 活塞推动 / 拉回 =====

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (!config.isEnabled()) return;
        movePistonEggs(event.getBlocks(), event.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (!config.isEnabled()) return;
        movePistonEggs(event.getBlocks(), event.getDirection());
    }

    /**
     * 活塞移动方块列表中的编号蛋: 绑定迁移到新位置。
     * <p>
     * 先快照全部 (原位置 → 记录), 再统一写新位置/清原位置,
     * 避免成行推动多枚蛋时迭代期修改 map 导致绑定互相覆盖。
     */
    private void movePistonEggs(List<Block> blocks, BlockFace direction) {
        List<Object[]> snapshot = new java.util.ArrayList<>(); // {原位置, 记录}
        for (Block block : blocks) {
            if (block.getType() != Material.DRAGON_EGG) continue;
            DragonRecord record = EggLore.fromBlock(block);
            if (record == null) continue;
            snapshot.add(new Object[]{block, record});
        }
        if (snapshot.isEmpty()) return;

        for (Object[] entry : snapshot) {
            Block block = (Block) entry[0];
            DragonRecord record = (DragonRecord) entry[1];
            Block target = block.getRelative(direction);
            EggLore.writeToBlock(target, record);
            EggLore.clearBlock(block);
            if (config.isDebug()) {
                plugin.getLogger().info("DragonMiao: 编号蛋被活塞移动, 绑定迁移 (egg="
                        + record.getEggIndex() + ", " + locKey(block) + " → " + locKey(target) + ")");
            }
        }
    }

    // ===== 路径 7: 右键传送 =====

    /**
     * 右键编号蛋方块触发原版传送: 立即清除旧绑定 (防脏条目误标后续同坐标普通蛋),
     * 延迟扫描 ±8 格内最近的未绑定龙蛋恢复绑定。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEggTeleport(PlayerInteractEvent event) {
        if (!config.isEnabled()) return;
        // 仅右键触发原版龙蛋传送 (左键破坏不走此路径)
        if (event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK) return;
        if (event.getClickedBlock() == null) return;
        Block block = event.getClickedBlock();
        if (block.getType() != Material.DRAGON_EGG) return;

        DragonRecord record = EggLore.fromBlock(block);
        if (record == null) return;

        String serialized = EggLore.serialize(record);
        EggLore.clearBlock(block);

        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            Block best = null;
            double bestDist = Double.MAX_VALUE;
            for (int dx = -8; dx <= 8; dx++) {
                for (int dy = -8; dy <= 8; dy++) {
                    for (int dz = -8; dz <= 8; dz++) {
                        Block nearby = block.getRelative(dx, dy, dz);
                        if (nearby.getType() != Material.DRAGON_EGG) continue;
                        if (EggLore.fromBlock(nearby) != null) continue;
                        double d = nearby.getLocation().distanceSquared(block.getLocation());
                        if (d < bestDist) {
                            bestDist = d;
                            best = nearby;
                        }
                    }
                }
            }
            if (best != null) {
                DragonRecord moved = EggLore.deserialize(serialized);
                if (moved != null) {
                    EggLore.writeToBlock(best, moved);
                    if (config.isDebug()) {
                        plugin.getLogger().info("DragonMiao: 编号蛋传送, 绑定转移到新位置 (egg="
                                + moved.getEggIndex() + ", loc=" + locKey(best) + ")");
                    }
                }
                return;
            }

            // 未找到方块: 蛋可能传送到空中, 原版已把它变成下落方块实体。
            // 手动登记到 fallingEggs, 由落地/落火把路径恢复编号。
            FallingBlock bestFb = null;
            double bestFbDist = Double.MAX_VALUE;
            for (var ent : block.getWorld().getNearbyEntities(
                    block.getLocation(), 10, 10, 10)) {
                if (!(ent instanceof FallingBlock fb)) continue;
                if (fb.getBlockData().getMaterial() != Material.DRAGON_EGG) continue;
                if (fallingEggs.containsKey(fb.getUniqueId())) continue;
                double d = fb.getLocation().distanceSquared(block.getLocation());
                if (d < bestFbDist) {
                    bestFbDist = d;
                    bestFb = fb;
                }
            }
            if (bestFb != null) {
                DragonRecord moved = EggLore.deserialize(serialized);
                if (moved != null) {
                    fallingEggs.put(bestFb.getUniqueId(), EggLore.serialize(moved));
                    fallingTimes.put(bestFb.getUniqueId(), System.currentTimeMillis());
                    if (config.isDebug()) {
                        plugin.getLogger().info("DragonMiao: 编号蛋传送后下落, 绑定登记到 FallingBlock (egg="
                                + moved.getEggIndex() + ")");
                    }
                }
            }
        }, 2L);
    }

    // ===== 工具 =====

    /** 周期性清理 (由主类注册 runTaskTimer 调用)。 */
    public void cleanup() {
        cleanupExpiredFalling();
        cleanupExpiredPending();
    }

    private void cleanupExpiredFalling() {
        long now = System.currentTimeMillis();
        for (var entry : fallingTimes.entrySet()) {
            if (now - entry.getValue() > FALLING_TRACK_TIMEOUT_MS) {
                fallingEggs.remove(entry.getKey());
                fallingTimes.remove(entry.getKey());
            }
        }
    }

    private void cleanupExpiredPending() {
        long now = System.currentTimeMillis();
        pendingBreakRecords.entrySet().removeIf(e -> now - e.getValue().time > PENDING_TIMEOUT_MS);
    }

    private static String locKey(Block block) {
        return block.getWorld().getName() + ":"
                + block.getX() + ":" + block.getY() + ":" + block.getZ();
    }

    /** 待恢复掉落缓存条目 (序列化 + 时间戳)。 */
    private static final class PendingDrop {
        final String serial;
        final long time;
        PendingDrop(String serial) {
            this.serial = serial;
            this.time = System.currentTimeMillis();
        }
    }
}