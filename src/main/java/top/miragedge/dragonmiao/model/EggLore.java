package top.miragedge.dragonmiao.model;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemLore;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import top.miragedge.dragonmiao.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 龙蛋 Lore 构建与 ItemStack 装配, 含 PDC (PersistentDataContainer) 序列化。
 * <p>
 * <b>PDC 是编号绑定的核心</b>: 龙蛋作为重力方块, 玩家通过"挖下方方块让它落到火把上"
 * 方式获取物品, 且可能反复放置-回收。为保证编号 lore 永不丢失, 将完整记录序列化到
 * PDC, 在方块↔物品的所有转换路径中主动转移 PDC (见 {@link top.miragedge.dragonmiao.listener.EggLifecycleListener})。
 * <p>
 * PDC 同时存于 Block (方块状态) 和 ItemStack (物品), key 相同:
 * <ul>
 *   <li>{@link #EGG_DATA_KEY} - String, 格式 "v1|globalIndex|eggIndex|killer|killTime|world"</li>
 * </ul>
 * 玩家名仅允许 [A-Za-z0-9_], 不含分隔符 |, 无需转义。
 * <p>
 * 使用 Paper 1.21+ Data Component API (DataComponentTypes.LORE)。
 * Lore 用 MiniMessage - Geyser 自动 fallback 不支持的标签。
 * 原版对自定义 Lore/CUSTOM_NAME 默认渲染斜体, 需显式 ITALIC=false。
 */
public final class EggLore {

    private static final MiniMessage MINI = MiniMessage.miniMessage();

    /** PDC key: 序列化的龙蛋记录 (Block 与 ItemStack 共用)。 */
    public static final NamespacedKey EGG_DATA_KEY = new NamespacedKey("dragonmiao", "egg_data");

    /** PDC value 前缀, 用于格式校验。 */
    private static final String DATA_PREFIX = "v1";

    /**
     * 方块位置 → 序列化记录的内存映射。
     * <p>
     * 龙蛋方块 (非 TileState) 没有 PDC, 用内存 Map 替代。key = world:x:y:z。
     * 服务器重启后丢失 - 此时存活的龙蛋方块变普通蛋 (无编号 lore), 不影响全局编号计数。
     * 龙蛋方块数量极少 (通常 ≤ 1), 内存开销可忽略。
     */
    private static final ConcurrentMap<String, String> BLOCK_STORE = new ConcurrentHashMap<>();

    private EggLore() {}

    /**
     * 强制关闭斜体。
     */
    private static Component noItalic(Component c) {
        return c.decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    // ===== 序列化 / 反序列化 =====

    /**
     * 将 DragonRecord 序列化为 PDC value 字符串。
     */
    public static String serialize(DragonRecord record) {
        return DATA_PREFIX
                + "|" + record.getGlobalIndex()
                + "|" + record.getEggIndex()
                + "|" + (record.getKillerName() != null ? record.getKillerName() : "?")
                + "|" + record.getKillTime()
                + "|" + (record.getWorldName() != null ? record.getWorldName() : "");
    }

    /**
     * 从 PDC value 字符串反序列化为 DragonRecord。
     *
     * @return 记录, 格式错误返回 null
     */
    public static DragonRecord deserialize(String value) {
        if (value == null || value.isEmpty()) return null;
        String[] parts = value.split("\\|", -1);
        if (parts.length < 6 || !DATA_PREFIX.equals(parts[0])) return null;
        try {
            DragonRecord record = new DragonRecord();
            record.setGlobalIndex(Integer.parseInt(parts[1]));
            record.setEggIndex(Integer.parseInt(parts[2]));
            record.setKillerName(parts[3].isEmpty() ? null : parts[3]);
            record.setKillTime(Long.parseLong(parts[4]));
            record.setWorldName(parts[5].isEmpty() ? null : parts[5]);
            return record;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 从 Block 位置读取龙蛋记录 (内存 Map)。
     */
    public static DragonRecord fromBlock(Block block) {
        if (block == null) return null;
        return deserialize(BLOCK_STORE.get(blockLocKey(block)));
    }

    /**
     * 从 ItemStack 的 PDC 读取龙蛋记录。
     */
    public static DragonRecord fromItem(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) return null;
        return readFromPDC(stack.getItemMeta().getPersistentDataContainer());
    }

    private static DragonRecord readFromPDC(PersistentDataContainer pdc) {
        if (pdc == null) return null;
        String value = pdc.get(EGG_DATA_KEY, PersistentDataType.STRING);
        return deserialize(value);
    }

    /**
     * 将记录写入 Block 位置 (内存 Map)。
     */
    public static void writeToBlock(Block block, DragonRecord record) {
        if (block == null || record == null) return;
        BLOCK_STORE.put(blockLocKey(block), serialize(record));
    }

    /**
     * 清除 Block 位置的记录 (方块不再是编号龙蛋时调用)。
     */
    public static void clearBlock(Block block) {
        if (block == null) return;
        BLOCK_STORE.remove(blockLocKey(block));
    }

    /**
     * 生成方块位置 key (world:x:y:z)。
     */
    private static String blockLocKey(Block block) {
        return block.getWorld().getName() + ":"
                + block.getX() + ":" + block.getY() + ":" + block.getZ();
    }

    // ===== Lore / ItemStack 构建 =====

    /**
     * 为龙蛋构建 lore 行 (eggIndex &lt; 1 返回空列表)。
     */
    public static List<Component> buildLore(DragonRecord record) {
        List<Component> lore = new ArrayList<>();
        if (record == null || record.getEggIndex() < 1) {
            return lore;
        }

        String indexStr = String.valueOf(record.getEggIndex());
        String killerName = record.getKillerName() != null ? record.getKillerName() : "???";
        String timeStr = TimeUtil.formatTimestamp(record.getKillTime());

        lore.add(noItalic(MINI.deserialize(
                "<gradient:#c084fc:#8b5cf6>✦ 服务器第 " + indexStr + " 枚龙蛋 ✦</gradient>")));
        lore.add(noItalic(MINI.deserialize(
                "<gray>获得者: <white>" + escapeMini(killerName) + "</white></gray>")));
        lore.add(noItalic(MINI.deserialize(
                "<gray>时  间: <white>" + escapeMini(timeStr) + "</white></gray>")));

        return lore;
    }

    /**
     * 构建完整的龙蛋 ItemStack (含 lore + 自定义名 + PDC)。
     * <p>
     * PDC 永久携带记录, 保证放置-回收循环中 lore 可重建。
     *
     * @param record         龙记录 (eggIndex 决定是否构建 lore)
     * @param specialEggName  特殊蛋显示名 (MiniMessage, null 则不设置)
     */
    public static ItemStack buildEggItem(DragonRecord record, String specialEggName) {
        ItemStack egg = new ItemStack(Material.DRAGON_EGG);

        // 1. 写入 PDC (无论是否特殊蛋, 都带 PDC 以便放置回收时识别)
        if (record != null) {
            egg.editMeta(meta -> {
                meta.getPersistentDataContainer().set(
                        EGG_DATA_KEY, PersistentDataType.STRING, serialize(record));
            });
        }

        // 2. lore (仅特殊蛋)
        if (record != null && record.getEggIndex() >= 1) {
            List<Component> loreLines = buildLore(record);
            if (!loreLines.isEmpty()) {
                ItemLore.Builder loreBuilder = ItemLore.lore();
                for (Component line : loreLines) {
                    loreBuilder.addLine(line);
                }
                egg.setData(DataComponentTypes.LORE, loreBuilder.build());
            }

            if (specialEggName != null && !specialEggName.isBlank()) {
                egg.setData(DataComponentTypes.CUSTOM_NAME,
                        noItalic(MINI.deserialize(specialEggName)));
            }
        }

        return egg;
    }

    /**
     * 给已存在的 ItemStack 补充 lore/custom name (从 PDC 重建, 用于放置回收后恢复)。
     * 不修改 PDC (PDC 已存在)。
     */
    public static void applyLoreFromPdc(ItemStack stack, String specialEggName) {
        if (stack == null || stack.getType() != Material.DRAGON_EGG) return;
        DragonRecord record = fromItem(stack);
        if (record == null || record.getEggIndex() < 1) return;

        List<Component> loreLines = buildLore(record);
        if (!loreLines.isEmpty()) {
            ItemLore.Builder loreBuilder = ItemLore.lore();
            for (Component line : loreLines) {
                loreBuilder.addLine(line);
            }
            stack.setData(DataComponentTypes.LORE, loreBuilder.build());
        }
        if (specialEggName != null && !specialEggName.isBlank()) {
            stack.setData(DataComponentTypes.CUSTOM_NAME,
                    noItalic(MINI.deserialize(specialEggName)));
        }
    }

    /**
     * 转义 MiniMessage 特殊字符 (&lt;, &gt;), 防止玩家名被解析为标签。
     */
    private static String escapeMini(String input) {
        if (input == null) return "";
        return input.replace("<", "\\<").replace(">", "\\>");
    }
}
