package top.miragedge.dragonmiao.model;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemLore;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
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
 * <b>v2 设计</b>: 编号只存在于「已认领的编号蛋物品」上 (egg-index ≥ 1)。
 * 普通蛋 (egg-index &lt; 1) 构建时保持原版物品, 不写任何 PDC ——
 * 调试命令 /dm egg 0 拿到的是真正的普通蛋, 玩家拾取时可正常触发认领。
 * <p>
 * <b>PDC 是编号绑定的核心</b>: 编号蛋放置→破坏/下落→再拾取时,
 * 由 {@link top.miragedge.dragonmiao.listener.EggLifecycleListener} 在
 * 方块↔物品转换路径中转移下列 key:
 * <ul>
 *   <li>{@link #EGG_DATA_KEY} - String, 格式 "v1|globalIndex|eggIndex|killer|killTime|world"</li>
 * </ul>
 * 玩家名不允许 '|' (Java/Bedrock), serialize 仍做 replace('|','_') 兜底清洗。
 * <p>
 * Lore 使用 Paper 1.21+ Data Component API (DataComponentTypes.LORE)。
 * 击杀者名/时间用 {@link Component#text} 拼接 (不经 MiniMessage), 杜绝注入。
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
     * 服务器重启后丢失 - 此时存活的编号蛋方块变普通蛋, 不影响全局编号计数与已认领状态。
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
     * 将 DragonRecord 序列化为 PDC value 字符串 (killer 清洗 '|', 防截断)。
     */
    public static String serialize(DragonRecord record) {
        String killer = record.getKillerName() != null
                ? record.getKillerName().replace("|", "_") : "?";
        return DATA_PREFIX
                + "|" + record.getGlobalIndex()
                + "|" + record.getEggIndex()
                + "|" + killer
                + "|" + record.getKillTime()
                + "|" + (record.getWorldName() != null ? record.getWorldName().replace("|", "_") : "");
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
     * 从 Block 位置读取龙蛋记录 (内存 Map, 仅限 DRAGON_EGG 方块)。
     */
    public static DragonRecord fromBlock(Block block) {
        if (block == null || block.getType() != Material.DRAGON_EGG) return null;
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
     * 清除 Block 位置的记录。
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
     * 为编号蛋构建 lore 行 (eggIndex &lt; 1 返回空列表)。
     * <p>
     * 击杀者/时间用 Component.text 直接拼接, 不经过 MiniMessage,
     * 玩家名含特殊字符也不会被解析成格式标签。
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
        lore.add(noItalic(Component.text("获得者: ", NamedTextColor.GRAY)
                .append(Component.text(killerName, NamedTextColor.WHITE))));
        lore.add(noItalic(Component.text("时  间: ", NamedTextColor.GRAY)
                .append(Component.text(timeStr, NamedTextColor.WHITE))));

        return lore;
    }

    /**
     * 构建完整的龙蛋 ItemStack。
     * <ul>
     *   <li>编号蛋 (egg-index ≥ 1): PDC + lore + 自定义名</li>
     *   <li>普通蛋: 原版物品, 无 PDC / lore / 自定义名</li>
     * </ul>
     *
     * @param record         龙记录 (eggIndex 决定是否构建编号蛋)
     * @param specialEggName 编号蛋显示名 (MiniMessage, null 则不设置)
     */
    public static ItemStack buildEggItem(DragonRecord record, String specialEggName) {
        ItemStack egg = new ItemStack(Material.DRAGON_EGG);
        if (record == null || record.getEggIndex() < 1) {
            return egg; // 普通蛋
        }

        // 写入 PDC (编号蛋)
        egg.editMeta(meta -> {
            meta.getPersistentDataContainer().set(
                    EGG_DATA_KEY, PersistentDataType.STRING, serialize(record));
        });

        // lore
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

        return egg;
    }
}
