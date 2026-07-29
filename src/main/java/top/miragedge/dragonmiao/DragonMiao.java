package top.miragedge.dragonmiao;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;
import top.miragedge.dragonmiao.command.DragonMiaoCommand;
import top.miragedge.dragonmiao.config.DragonMiaoConfig;
import top.miragedge.dragonmiao.data.DragonDataStore;
import top.miragedge.dragonmiao.listener.DragonDeathListener;
import top.miragedge.dragonmiao.listener.DragonRespawnListener;
import top.miragedge.dragonmiao.listener.EggPickupListener;
import top.miragedge.dragonmiao.listener.PlayerEndEnterListener;
import top.miragedge.dragonmiao.manager.BroadcastManager;
import top.miragedge.dragonmiao.manager.DragonTracker;
import top.miragedge.dragonmiao.manager.EggRegistry;
import top.miragedge.dragonmiao.util.MessageUtil;

/**
 * DragonMiao 主类 - 龙蛋再生 & 击杀追踪系统。
 * <p>
 * 启动顺序:
 * <ol>
 *   <li>saveDefaultConfig - 释放 config.yml 到插件数据目录</li>
 *   <li>构建 DragonMiaoConfig 包装层</li>
 *   <li>MessageUtil.init - 反射检测 Floodgate</li>
 *   <li>DragonDataStore.load + migrateIfNeeded - 加载/迁移数据</li>
 *   <li>构建 DragonTracker / EggRegistry / BroadcastManager</li>
 *   <li>注册事件监听器</li>
 *   <li>注册 /dragonmiao 命令</li>
 * </ol>
 */
public final class DragonMiao extends JavaPlugin {

    private DragonMiaoConfig config;
    private DragonDataStore dataStore;
    private DragonTracker tracker;
    private EggRegistry eggRegistry;
    private BroadcastManager broadcastManager;

    @Override
    public void onEnable() {
        // 1. 配置
        saveDefaultConfig();
        config = new DragonMiaoConfig(getConfig());

        // 2. 消息工具初始化 (反射检测 Floodgate)
        MessageUtil.init(getLogger());

        // 3. 数据持久化层
        dataStore = new DragonDataStore(this, config.getStorageFile());
        dataStore.load();
        dataStore.migrateIfNeeded();
        cleanupInconsistentAliveState();

        // 4. 核心管理器
        tracker = new DragonTracker(dataStore);
        eggRegistry = new EggRegistry(dataStore, config);
        broadcastManager = new BroadcastManager(config);

        // 5. 注册事件监听器
        var plugin = this;
        getServer().getPluginManager().registerEvents(
                new DragonDeathListener(plugin, config, tracker, eggRegistry, broadcastManager), this);
        getServer().getPluginManager().registerEvents(
                new DragonRespawnListener(config, tracker, broadcastManager), this);
        getServer().getPluginManager().registerEvents(
                new PlayerEndEnterListener(config, tracker), this);
        getServer().getPluginManager().registerEvents(
                new EggPickupListener(plugin, config, tracker), this);

        // 6. 注册命令
        var command = new DragonMiaoCommand(this, config, dataStore, tracker);
        var pluginCommand = getCommand("dragonmiao");
        if (pluginCommand != null) {
            pluginCommand.setExecutor(command);
            pluginCommand.setTabCompleter(command);
        }

        getLogger().info("DragonMiao v" + getPluginMeta().getVersion() + " 已启用。");
        getLogger().info("  全局龙数: " + tracker.getGlobalDragonCounter()
                + " | 全局蛋数: " + tracker.getGlobalEggCounter());
    }

    @Override
    public void onDisable() {
        if (dataStore != null) {
            dataStore.save();
        }
        getLogger().info("DragonMiao 已禁用, 数据已保存。");
    }

    /**
     * 校验 isAlive 状态与实际龙实体匹配。
     * <p>
     * 服务器异常重启或龙被 /kill 等方式移除后, isAlive 可能仍为 true 但世界无龙实体,
     * 导致下次复活事件被跳过。此处启动时清理不一致状态。
     */
    private void cleanupInconsistentAliveState() {
        for (World world : Bukkit.getWorlds()) {
            if (world.getEnvironment() != World.Environment.THE_END) continue;
            String name = world.getName();
            if (dataStore.isAlive(name)) {
                boolean hasDragon = !world.getEntitiesByClass(
                        org.bukkit.entity.EnderDragon.class).isEmpty();
                if (!hasDragon) {
                    getLogger().warning("DragonMiao: 世界 " + name
                            + " 标记 isAlive=true 但无龙实体, 重置状态。");
                    dataStore.setAlive(name, false);
                }
            }
        }
    }
}
