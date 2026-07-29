package top.miragedge.dragonmiao.model;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemLore;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import top.miragedge.dragonmiao.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 龙蛋 Lore 构建与 ItemStack 装配。
 * <p>
 * 使用 Paper 1.21+ Data Component API (DataComponentTypes.LORE)。
 * Lore 全部使用 MiniMessage 格式 - Geyser 在转换 Adventure Component
 * 到 Bedrock 协议时, 不支持的标签 (如 gradient) 会自动 fallback 到纯文本颜色,
 * 因此无需为 Bedrock 单独构建 lore。
 * <p>
 * 注意: 原版对带自定义 Lore/CUSTOM_NAME 的物品默认渲染为斜体,
 * 需显式设置 TextDecoration.ITALIC=false 关闭斜体。
 */
public final class EggLore {

    private static final MiniMessage MINI = MiniMessage.miniMessage();

    private EggLore() {}

    /**
     * 强制关闭斜体 (原版对自定义 lore/name 默认渲染斜体)。
     */
    private static Component noItalic(Component c) {
        return c.decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    /**
     * 为龙蛋构建 lore 行 (前 N 枚带 lore, 其余返回空列表)。
     */
    public static List<Component> buildLore(DragonRecord record) {
        List<Component> lore = new ArrayList<>();
        if (record.getEggIndex() < 1) {
            return lore;
        }

        String indexStr = String.valueOf(record.getEggIndex());
        String killerName = record.getKillerName() != null ? record.getKillerName() : "???";
        String timeStr = TimeUtil.formatTimestamp(record.getKillTime());

        // 第 1 行 - 渐变色标题
        lore.add(noItalic(MINI.deserialize(
                "<gradient:#c084fc:#8b5cf6>✦ 服务器第 " + indexStr + " 枚龙蛋 ✦</gradient>")));

        // 第 2 行 - 击杀者
        lore.add(noItalic(MINI.deserialize(
                "<gray>击杀者: <white>" + escapeMini(killerName) + "</white></gray>")));

        // 第 3 行 - 时间
        lore.add(noItalic(MINI.deserialize(
                "<gray>时  间: <white>" + escapeMini(timeStr) + "</white></gray>")));

        // 首龙特殊标记
        if (record.isFirstDragon()) {
            lore.add(noItalic(MINI.deserialize(
                    "<light_purple>★ 该世界首条末影龙 ★</light_purple>")));
        }

        return lore;
    }

    /**
     * 构建完整的龙蛋 ItemStack (含 lore 与自定义名)。
     * <p>
     * 调用方负责保证: record.eggIndex &lt; 1 时传 specialEggName=null (普通蛋不设名)。
     *
     * @param record         龙记录 (eggIndex 决定是否构建 lore)
     * @param specialEggName  特殊蛋显示名 (MiniMessage, null 则不设置)
     */
    public static ItemStack buildEggItem(DragonRecord record, String specialEggName) {
        ItemStack egg = new ItemStack(Material.DRAGON_EGG);

        // buildLore 内部已判断 eggIndex < 1 返回空列表
        List<Component> loreLines = buildLore(record);
        if (!loreLines.isEmpty()) {
            ItemLore.Builder loreBuilder = ItemLore.lore();
            for (Component line : loreLines) {
                loreBuilder.addLine(line);
            }
            egg.setData(DataComponentTypes.LORE, loreBuilder.build());
        }

        if (specialEggName != null && !specialEggName.isBlank()) {
            // CUSTOM_NAME 同样需要关闭斜体
            egg.setData(DataComponentTypes.CUSTOM_NAME,
                    noItalic(MINI.deserialize(specialEggName)));
        }

        return egg;
    }

    /**
     * 转义 MiniMessage 特殊字符 (<, >), 防止玩家名/时间被解析为标签。
     */
    private static String escapeMini(String input) {
        if (input == null) return "";
        return input.replace("<", "\\<").replace(">", "\\>");
    }
}
