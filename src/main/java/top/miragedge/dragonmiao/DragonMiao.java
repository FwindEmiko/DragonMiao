package top.miragedge.dragonmiao;

import org.bukkit.plugin.java.JavaPlugin;
import top.miragedge.dragonmiao.command.DragonMiaoCommand;
import top.miragedge.dragonmiao.config.DragonMiaoConfig;
import top.miragedge.dragonmiao.data.DragonDataStore;
import top.miragedge.dragonmiao.listener.DragonDeathListener;
import top.miragedge.dragonmiao.listener.EggLifecycleListener;
import top.miragedge.dragonmiao.manager.BroadcastManager;
import top.miragedge.dragonmiao.manager.DragonTracker;

/**
 * DragonMiao 主类 - 龙蛋编号 & 全服龙数统计。
 * <p>
 * 启动顺序:
 * <ol>
 *   <li>saveDefaultConfig - 释放 config.yml 到插件数据目录</li>
 *   <li>构建 DragonMiaoConfig 包装层</li>
 *   <li>DragonDataStore.load + migrateIfNeeded + syncEggIndexes - 加载/迁移/编号同步</li>
 *   <li>构建 DragonTracker / BroadcastManager</li>
 *   <li>注册龙死亡事件监听器</li>
 *   <li>注册 /dragonmiao 命令</li>
 * </ol>
 */
public final class DragonMiao extends JavaPlugin {

    private DragonMiaoConfig config;
    private DragonDataStore dataStore;
    private DragonTracker tracker;
    private BroadcastManager broadcastManager;
    private EggLifecycleListener eggLifecycleListener;

    @Override
    public void onEnable() {
        // 1. 配置
        saveDefaultConfig();
        config = new DragonMiaoConfig(getConfig());

        // 2. 数据持久化层 (迁移 + 幂等编号同步, 兼容 special-egg-count 配置调整)
        dataStore = new DragonDataStore(this, config.getStorageFile());
        dataStore.load();
        dataStore.migrateIfNeeded(config.getSpecialEggCount());
        dataStore.syncEggIndexes(config.getSpecialEggCount());

        // 3. 核心管理器
        tracker = new DragonTracker(dataStore, config);
        broadcastManager = new BroadcastManager(config);

        // 4. 注册事件监听器 (龙死亡 + 龙蛋全生命周期 PDC 转移)
        getServer().getPluginManager().registerEvents(
                new DragonDeathListener(this, config, tracker, broadcastManager), this);
        eggLifecycleListener = new EggLifecycleListener(this, config, tracker);
        getServer().getPluginManager().registerEvents(eggLifecycleListener, this);

        // 5. 周期性清理内存绑定缓存 (落蛋/破坏缓存的超时条目)
        getServer().getScheduler().runTaskTimer(this,
                () -> { if (eggLifecycleListener != null) eggLifecycleListener.cleanup(); },
                1200L, 1200L); // 每 60 秒

        // 6. 注册命令
        var command = new DragonMiaoCommand(this, config, dataStore, tracker);
        var pluginCommand = getCommand("dragonmiao");
        if (pluginCommand != null) {
            pluginCommand.setExecutor(command);
            pluginCommand.setTabCompleter(command);
        }

        getLogger().info("DragonMiao v" + getPluginMeta().getVersion() + " 已启用。");
        getLogger().info("  全局龙数: " + tracker.getGlobalDragonCounter()
                + " | 已编号蛋: " + tracker.getClaimedEggCount()
                + "/" + config.getSpecialEggCount());
    }

    @Override
    public void onDisable() {
        if (dataStore != null) {
            dataStore.save();
        }
        getLogger().info("DragonMiao 已禁用, 数据已保存。");
    }
}