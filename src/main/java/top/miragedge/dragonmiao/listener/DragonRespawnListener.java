package top.miragedge.dragonmiao.listener;

import org.bukkit.World;
import org.bukkit.entity.EnderDragon;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import top.miragedge.dragonmiao.config.DragonMiaoConfig;
import top.miragedge.dragonmiao.manager.BroadcastManager;
import top.miragedge.dragonmiao.manager.DragonTracker;
import top.miragedge.dragonmiao.model.DragonRecord;

/**
 * 末影龙复活事件监听器 - 通过 CreatureSpawnEvent 检测龙生成。
 * <p>
 * 主方案: 监听 CreatureSpawnEvent 过滤 EnderDragon + THE_END。
 * 接受的 spawn 原因: NATURAL (玩家放末影水晶), COMMAND (调试), SPAWNER_EGG (插件生成)。
 * <p>
 * 不接受 BUILD_SNOWMAN / DEFAULT 等非复活原因。
 */
public final class DragonRespawnListener implements Listener {

    private final DragonMiaoConfig config;
    private final DragonTracker tracker;
    private final BroadcastManager broadcastManager;

    public DragonRespawnListener(DragonMiaoConfig config,
                                  DragonTracker tracker,
                                  BroadcastManager broadcastManager) {
        this.config = config;
        this.tracker = tracker;
        this.broadcastManager = broadcastManager;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDragonSpawn(CreatureSpawnEvent event) {
        if (!config.isEnabled()) return;
        if (event.isCancelled()) return;

        // 仅 EnderDragon
        if (!(event.getEntity() instanceof EnderDragon)) return;

        // 仅 THE_END
        World world = event.getEntity().getWorld();
        if (world.getEnvironment() != World.Environment.THE_END) return;

        // 过滤 spawn 原因
        SpawnReason reason = event.getSpawnReason();
        if (!isRespawnReason(reason)) return;

        // 已有龙存活时跳过 (避免误触发, 例如多龙数据包)
        if (tracker.isAlive(world.getName())) return;

        // 触发复活流程
        DragonRecord record = tracker.onDragonRespawn(world);
        broadcastManager.broadcastRespawn(record);
    }

    private boolean isRespawnReason(SpawnReason reason) {
        return switch (reason) {
            case NATURAL, COMMAND, SPAWNER_EGG, CUSTOM -> true;
            default -> false;
        };
    }
}
