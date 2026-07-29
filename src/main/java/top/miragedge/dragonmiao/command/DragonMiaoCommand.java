package top.miragedge.dragonmiao.command;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import top.miragedge.dragonmiao.config.DragonMiaoConfig;
import top.miragedge.dragonmiao.data.DragonDataStore;
import top.miragedge.dragonmiao.manager.DragonTracker;
import top.miragedge.dragonmiao.model.DragonRecord;
import top.miragedge.dragonmiao.model.EggLore;
import top.miragedge.dragonmiao.util.TimeUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * /dragonmiao 管理命令。
 * <pre>
 * /dragonmiao reload          - 重载配置           [admin]
 * /dragonmiao stats [world]   - 查看指定 (或当前) 世界统计  [stats]
 * /dragonmiao egg [index]     - 获取指定编号的龙蛋 (调试)   [admin]
 * /dragonmiao reset &lt;world&gt;   - 重置世界数据 (需二次确认)  [admin]
 * </pre>
 * <p>
 * 权限: reload/egg/reset 需 dragonmiao.admin; stats 需 dragonmiao.stats (默认 true)。
 */
public final class DragonMiaoCommand implements CommandExecutor, TabCompleter {

    private static final long RESET_CONFIRM_TIMEOUT_MS = TimeUnit.SECONDS.toMillis(30);

    private final Plugin plugin;
    private final DragonMiaoConfig config;
    private final DragonDataStore dataStore;
    private final DragonTracker tracker;
    private final Map<String, Long> pendingResets = new HashMap<>();

    public DragonMiaoCommand(Plugin plugin,
                               DragonMiaoConfig config,
                               DragonDataStore dataStore,
                               DragonTracker tracker) {
        this.plugin = plugin;
        this.config = config;
        this.dataStore = dataStore;
        this.tracker = tracker;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                              @NotNull String label, @NotNull String[] args) {
        if (args.length == 0) {
            sendHelp(sender, label);
            return true;
        }

        switch (args[0].toLowerCase()) {
            case "reload" -> {
                if (requirePerm(sender, "dragonmiao.admin", label)) handleReload(sender);
            }
            case "stats" -> {
                if (requirePerm(sender, "dragonmiao.stats", label)) handleStats(sender, args);
            }
            case "egg" -> {
                if (requirePerm(sender, "dragonmiao.admin", label)) handleEgg(sender, args);
            }
            case "reset" -> {
                if (requirePerm(sender, "dragonmiao.admin", label)) handleReset(sender, args);
            }
            default -> sendHelp(sender, label);
        }
        return true;
    }

    /**
     * 权限检查, 缺权限时发送提示。返回 true 表示已通过 (用于短路条件)。
     */
    private boolean requirePerm(CommandSender sender, String perm, String label) {
        if (sender.hasPermission(perm)) return true;
        sender.sendMessage(Component.text("你没有权限执行此命令。", NamedTextColor.RED));
        return false;
    }

    private void sendHelp(CommandSender sender, String label) {
        sender.sendMessage(Component.text("=== DragonMiao 命令 ===", NamedTextColor.LIGHT_PURPLE));
        sender.sendMessage(Component.text("/" + label + " reload", NamedTextColor.AQUA)
                .append(Component.text(" - 重载配置 [admin]", NamedTextColor.GRAY)));
        sender.sendMessage(Component.text("/" + label + " stats [world]", NamedTextColor.AQUA)
                .append(Component.text(" - 查看统计 [stats]", NamedTextColor.GRAY)));
        sender.sendMessage(Component.text("/" + label + " egg [index]", NamedTextColor.AQUA)
                .append(Component.text(" - 获取指定编号龙蛋 (调试) [admin]", NamedTextColor.GRAY)));
        sender.sendMessage(Component.text("/" + label + " reset <world>", NamedTextColor.AQUA)
                .append(Component.text(" - 重置世界数据 (需二次确认) [admin]", NamedTextColor.GRAY)));
    }

    private void handleReload(CommandSender sender) {
        plugin.reloadConfig();
        config.refresh(plugin.getConfig());
        sender.sendMessage(Component.text("DragonMiao 配置已重载。", NamedTextColor.GREEN));

        if (sender instanceof Player player) {
            var sound = config.getReloadSound();
            if (sound != null) {
                player.playSound(player.getLocation(), sound,
                        config.getReloadSoundVolume(), config.getReloadSoundPitch());
            }
        }
    }

    private void handleStats(CommandSender sender, String[] args) {
        String worldName;
        if (args.length >= 2) {
            worldName = args[1];
        } else if (sender instanceof Player player) {
            worldName = player.getWorld().getName();
        } else {
            sender.sendMessage(Component.text("控制台必须指定世界名: /dragonmiao stats <world>", NamedTextColor.RED));
            return;
        }

        // 校验世界是否存在
        boolean exists = Bukkit.getWorlds().stream().map(World::getName)
                .anyMatch(worldName::equals);
        if (!exists) {
            sender.sendMessage(Component.text("世界 [" + worldName + "] 不存在。", NamedTextColor.RED));
            return;
        }

        sender.sendMessage(Component.text("=== DragonMiao 统计 ===", NamedTextColor.LIGHT_PURPLE));
        sender.sendMessage(Component.text("全局龙数: ", NamedTextColor.GRAY)
                .append(Component.text(tracker.getGlobalDragonCounter(), NamedTextColor.GOLD)));
        sender.sendMessage(Component.text("全局蛋数: ", NamedTextColor.GRAY)
                .append(Component.text(tracker.getGlobalEggCounter(), NamedTextColor.GOLD)));

        int worldDragons = tracker.getWorldDragonCounter(worldName);
        int worldEggs = tracker.getWorldEggCounter(worldName);
        boolean alive = tracker.isAlive(worldName);

        sender.sendMessage(Component.text("世界 [" + worldName + "]:", NamedTextColor.AQUA));
        sender.sendMessage(Component.text("  龙数: ", NamedTextColor.GRAY)
                .append(Component.text(worldDragons, NamedTextColor.GOLD)));
        sender.sendMessage(Component.text("  蛋数: ", NamedTextColor.GRAY)
                .append(Component.text(worldEggs, NamedTextColor.GOLD)));
        sender.sendMessage(Component.text("  当前存活: ", NamedTextColor.GRAY)
                .append(Component.text(alive ? "是" : "否",
                        alive ? NamedTextColor.GREEN : NamedTextColor.RED)));

        long firstEnter = tracker.getFirstPlayerEnterTime(worldName);
        if (firstEnter > 0) {
            String firstName = tracker.getFirstPlayerName(worldName);
            sender.sendMessage(Component.text("  首入玩家: ", NamedTextColor.GRAY)
                    .append(Component.text(firstName != null ? firstName : "???", NamedTextColor.YELLOW))
                    .append(Component.text("  时间: ", NamedTextColor.GRAY))
                    .append(Component.text(TimeUtil.formatTimestamp(firstEnter),
                            NamedTextColor.YELLOW)));
        }

        // 最近 5 条记录 (倒序: 最新 -> 较旧)
        List<DragonRecord> records = tracker.getRecords(worldName);
        if (!records.isEmpty()) {
            int show = Math.min(5, records.size());
            sender.sendMessage(Component.text("  最近 " + show + " 条记录:", NamedTextColor.GRAY));
            for (int i = records.size() - 1; i >= Math.max(0, records.size() - 5); i--) {
                DragonRecord r = records.get(i);
                sender.sendMessage(Component.text("    #" + r.getGlobalIndex()
                        + " 击杀者=" + (r.getKillerName() != null ? r.getKillerName() : "???")
                        + " 蛋编号=" + r.getEggIndex()
                        + " 存活=" + TimeUtil.formatDuration(r.getDurationSeconds()),
                        NamedTextColor.WHITE));
            }
        }
    }

    private void handleEgg(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Component.text("此命令仅玩家可用。", NamedTextColor.RED));
            return;
        }

        int eggIndex = 1;
        if (args.length >= 2) {
            try {
                eggIndex = Integer.parseInt(args[1]);
            } catch (NumberFormatException e) {
                sender.sendMessage(Component.text("编号必须为整数: /dragonmiao egg [index]", NamedTextColor.RED));
                return;
            }
        }

        int specialCount = config.getSpecialEggCount();
        // 范围: 0 (普通蛋) 或 1-specialCount
        if (eggIndex < 0 || eggIndex > specialCount) {
            sender.sendMessage(Component.text("编号范围: 0 (普通蛋) ~ " + specialCount, NamedTextColor.RED));
            return;
        }

        boolean isSpecial = eggIndex >= 1;
        DragonRecord tempRecord = new DragonRecord(0, "manual");
        tempRecord.setEggIndex(eggIndex);
        tempRecord.setKillerName(player.getName());
        tempRecord.setKillTime(System.currentTimeMillis());
        tempRecord.setFirstDragon(false);

        // 普通蛋不传 eggName (保持纯原版外观)
        String eggName = isSpecial ? config.getEggNameJe() : null;
        ItemStack egg = EggLore.buildEggItem(tempRecord, eggName);

        // addItem 返回未添加的 ItemStack map (背包满时)
        Map<Integer, ItemStack> overflow = player.getInventory().addItem(egg);
        if (!overflow.isEmpty()) {
            // 背包满: 在玩家脚下掉落
            for (ItemStack remain : overflow.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), remain);
            }
            player.sendMessage(Component.text("背包已满, 龙蛋已掉落至脚下。", NamedTextColor.YELLOW));
        }

        player.sendMessage(Component.text("已获得龙蛋 (编号: " + eggIndex + ")", NamedTextColor.GREEN));
    }

    private void handleReset(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(Component.text("用法: /dragonmiao reset <world>", NamedTextColor.RED));
            return;
        }

        String worldName = args[1];
        String key = sender.getName() + ":" + worldName;
        long now = System.currentTimeMillis();

        // 清理过期 pending 项 (惰性 GC)
        pendingResets.entrySet().removeIf(e -> (now - e.getValue()) > RESET_CONFIRM_TIMEOUT_MS);

        Long pending = pendingResets.get(key);
        if (pending == null || (now - pending) > RESET_CONFIRM_TIMEOUT_MS) {
            // 第一次: 提示确认
            pendingResets.put(key, now);
            sender.sendMessage(Component.text("⚠ 即将重置世界 [" + worldName + "] 的所有数据!",
                    NamedTextColor.YELLOW));
            sender.sendMessage(Component.text("再次执行 /dragonmiao reset " + worldName
                    + " 以确认 (30 秒内有效)。", NamedTextColor.YELLOW));
            return;
        }

        // 第二次: 执行重置
        pendingResets.remove(key);
        try {
            dataStore.resetWorld(worldName);
            sender.sendMessage(Component.text("世界 [" + worldName + "] 数据已重置。", NamedTextColor.GREEN));
        } catch (Throwable t) {
            plugin.getLogger().log(Level.SEVERE,
                    "DragonMiao: 重置世界 " + worldName + " 失败", t);
            sender.sendMessage(Component.text("重置失败, 详见控制台日志。", NamedTextColor.RED));
        }
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command,
                                       @NotNull String alias, @NotNull String[] args) {
        List<String> result = new ArrayList<>();
        if (args.length == 1) {
            String prefix = args[0].toLowerCase();
            for (String sub : List.of("reload", "stats", "egg", "reset")) {
                if (sub.startsWith(prefix)) result.add(sub);
            }
        } else if (args.length == 2 && (args[0].equalsIgnoreCase("stats") || args[0].equalsIgnoreCase("reset"))) {
            String prefix = args[1].toLowerCase();
            for (var world : Bukkit.getWorlds()) {
                if (world.getName().toLowerCase().startsWith(prefix)) {
                    result.add(world.getName());
                }
            }
        } else if (args.length == 2 && args[0].equalsIgnoreCase("egg")) {
            String prefix = args[1];
            for (int i = 0; i <= config.getSpecialEggCount(); i++) {
                String s = String.valueOf(i);
                if (s.startsWith(prefix)) result.add(s);
            }
        }
        return result;
    }
}
