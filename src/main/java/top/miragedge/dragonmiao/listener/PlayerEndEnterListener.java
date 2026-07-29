package top.miragedge.dragonmiao.listener;

import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import top.miragedge.dragonmiao.config.DragonMiaoConfig;
import top.miragedge.dragonmiao.manager.DragonTracker;

/**
 * 玩家进入末地事件监听器 - 用于首龙兜底计时。
 * <p>
 * 当玩家首次从非末地维度进入末地时, 记录时间戳作为该世界"首龙存活计时"起点。
 * 仅在本世界从未击杀过龙且未记录过首入时间时生效。
 */
public final class PlayerEndEnterListener implements Listener {

    private final DragonMiaoConfig config;
    private final DragonTracker tracker;

    public PlayerEndEnterListener(DragonMiaoConfig config, DragonTracker tracker) {
        this.config = config;
        this.tracker = tracker;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        if (!config.isEnabled()) return;
        if (!config.isFirstDragonFallbackEnabled()) return;

        // PlayerChangedWorldEvent 仅有 getFrom() 返回"切换前"世界; 当前世界通过玩家获取
        World from = event.getFrom();
        Player player = event.getPlayer();
        World to = player.getWorld();

        // 仅进入末地 (排除从末地切出)
        if (to.getEnvironment() != World.Environment.THE_END) return;
        if (from.getEnvironment() == World.Environment.THE_END) return;

        tracker.onPlayerEnterEnd(to, player);
    }
}
