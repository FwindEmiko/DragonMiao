package top.miragedge.dragonmiao.listener;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import top.miragedge.dragonmiao.config.DragonMiaoConfig;
import top.miragedge.dragonmiao.manager.DragonTracker;
import top.miragedge.dragonmiao.model.DragonRecord;
import top.miragedge.dragonmiao.model.EggLore;

import java.util.List;
import java.util.logging.Level;

/**
 * 龙蛋物品获取监听器。
 * <p>
 * 核心思路: 不碰原版龙蛋方块 (保留点击传送、重力下落等全部原版行为),
 * 仅在玩家"拿到手"龙蛋物品 (ItemStack) 时, 从待分配队列弹出编号并给该物品加 lore。
 * <p>
 * <b>识别"新产生的龙蛋"的关键</b>:
 * 原版龙蛋方块被破坏时产生的掉落物, 通过 PDC (PersistentDataContainer) 标记,
 * 后续击杀时主动掉落的物品用同样的 PDC 标记。
 * EggPickupListener 仅处理带 PDC 标记的龙蛋, 避免误给玩家从箱子/交易拿的旧蛋加 lore。
 * <p>
 * PDC 标记流程:
 * <ol>
 *   <li>首龙方块存在: DragonDeathListener 不碰方块, 记录入队</li>
 *   <li>玩家破坏方块: BlockBreakEvent 检测到 DRAGON_EGG 方块, 标记"下一个掉落物需加 PDC"</li>
 *   <li>方块掉落物生成: BlockDropItemEvent 给每个 DRAGON_EGG 掉落物打 PDC 标记</li>
 *   <li>玩家捡起: EntityPickupItemEvent 检测 PDC 标记, 从队列弹出编号加 lore</li>
 * </ol>
 */
public final class EggPickupListener implements Listener {

    /** PDC key: 标记此掉落物是"龙死亡新产生的龙蛋", 需要从队列分配编号。 */
    static final NamespacedKey EGG_MARKER_KEY = new NamespacedKey("dragonmiao", "pending_egg");

    private final Plugin plugin;
    private final DragonMiaoConfig config;
    private final DragonTracker tracker;

    /** 标记: 下一次 BlockDropItemEvent 中的 DRAGON_EGG 掉落物需打 PDC 标记。 */
    private boolean markNextDrop = false;

    public EggPickupListener(Plugin plugin,
                               DragonMiaoConfig config,
                               DragonTracker tracker) {
        this.plugin = plugin;
        this.config = config;
        this.tracker = tracker;
    }

    /**
     * 玩家破坏龙蛋方块 (首龙场景)。
     * <p>
     * 标记下一次该方块的掉落物需打 PDC 标记。
     * 不取消事件, 保留原版破坏行为 (精准采集掉蛋 / 普通破坏消失)。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDragonEggBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (block.getType() != Material.DRAGON_EGG) return;

        // 仅当有待分配编号时才标记 (避免给已无编号的旧方块蛋打标)
        if (!tracker.hasPendingEgg()) return;

        // 标记下一次掉落物需打 PDC
        markNextDrop = true;
    }

    /**
     * 方块掉落物生成 (首龙方块被破坏后)。
     * <p>
     * 给龙蛋掉落物打 PDC 标记, 使后续捡起事件能识别。
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockDropItem(BlockDropItemEvent event) {
        if (!markNextDrop) return;

        // 仅处理本次破坏的掉落物
        List<Item> drops = event.getItems();
        for (Item item : drops) {
            ItemStack stack = item.getItemStack();
            if (stack.getType() != Material.DRAGON_EGG) continue;
            stack.editMeta(meta -> {
                PersistentDataContainer pdc = meta.getPersistentDataContainer();
                pdc.set(EGG_MARKER_KEY, PersistentDataType.BYTE, (byte) 1);
            });
            item.setItemStack(stack);
        }
        markNextDrop = false;
    }

    /**
     * 玩家捡起物品。
     * <p>
     * 仅处理带 PDC 标记的龙蛋 (新产生的蛋), 旧蛋不受影响。
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player)) return;

        Item itemEntity = event.getItem();
        ItemStack stack = itemEntity.getItemStack();
        if (stack.getType() != Material.DRAGON_EGG) return;

        // 必须带 PDC 标记才是"新产生的蛋"
        if (!hasEggMarker(stack)) return;

        applyPendingLore(stack);
        // 清除标记 (已分配编号)
        stack.editMeta(meta -> {
            meta.getPersistentDataContainer().remove(EGG_MARKER_KEY);
        });
        itemEntity.setItemStack(stack);
    }

    private boolean hasEggMarker(ItemStack stack) {
        if (!stack.hasItemMeta()) return false;
        return stack.getItemMeta().getPersistentDataContainer()
                .has(EGG_MARKER_KEY, PersistentDataType.BYTE);
    }

    /**
     * 给 ItemStack 应用待分配编号的 lore。
     * <p>
     * 若队列空则不做任何操作 (保留 PDC 标记, 下次捡起仍可分配)。
     */
    private void applyPendingLore(ItemStack stack) {
        if (!tracker.hasPendingEgg()) return;

        DragonRecord record;
        try {
            record = tracker.popPendingEgg();
        } catch (Throwable t) {
            plugin.getLogger().log(Level.WARNING,
                    "DragonMiao: 弹出待分配龙蛋记录失败", t);
            return;
        }
        if (record == null) return;

        boolean isSpecial = record.getEggIndex() >= 1;
        String eggName = isSpecial ? config.getEggNameJe() : null;
        ItemStack decorated = EggLore.buildEggItem(record, eggName);

        // 用 decorated 的 meta 覆盖原 stack 的 meta (保留数量)
        stack.setItemMeta(decorated.getItemMeta());
    }
}
