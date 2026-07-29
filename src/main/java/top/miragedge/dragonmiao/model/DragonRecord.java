package top.miragedge.dragonmiao.model;

import java.util.UUID;

/**
 * 单条末影龙击杀记录 (持久化到 data.yml)。
 * <p>
 * 字段说明:
 * <ul>
 *   <li>globalIndex - 全服第 N 条龙 (跨世界累计)</li>
 *   <li>worldName - 所在世界名 (多末地支持)</li>
 *   <li>eggIndex - 对应蛋编号 (1-10=有 lore, 0=普通蛋)</li>
 *   <li>durationSeconds - 存活秒数 = killTime - respawnTime</li>
 * </ul>
 */
public class DragonRecord {

    private int globalIndex;
    private String killerName;
    private UUID killerUuid;
    private long respawnTime;       // 复活开始时间戳(ms), 首龙=玩家首次进入末地时间
    private long killTime;         // 击杀时间戳(ms)
    private long durationSeconds;
    private int eggIndex;
    private String worldName;
    private boolean firstDragon;   // 是否为该世界首条龙 (用于触发首龙消息)

    public DragonRecord() {}

    public DragonRecord(int globalIndex, String worldName) {
        this.globalIndex = globalIndex;
        this.worldName = worldName;
    }

    public int getGlobalIndex() { return globalIndex; }
    public void setGlobalIndex(int globalIndex) { this.globalIndex = globalIndex; }

    public String getKillerName() { return killerName; }
    public void setKillerName(String killerName) { this.killerName = killerName; }

    public UUID getKillerUuid() { return killerUuid; }
    public void setKillerUuid(UUID killerUuid) { this.killerUuid = killerUuid; }

    public long getRespawnTime() { return respawnTime; }
    public void setRespawnTime(long respawnTime) { this.respawnTime = respawnTime; }

    public long getKillTime() { return killTime; }
    public void setKillTime(long killTime) { this.killTime = killTime; }

    public long getDurationSeconds() { return durationSeconds; }
    public void setDurationSeconds(long durationSeconds) { this.durationSeconds = durationSeconds; }

    public int getEggIndex() { return eggIndex; }
    public void setEggIndex(int eggIndex) { this.eggIndex = eggIndex; }

    public String getWorldName() { return worldName; }
    public void setWorldName(String worldName) { this.worldName = worldName; }

    public boolean isFirstDragon() { return firstDragon; }
    public void setFirstDragon(boolean firstDragon) { this.firstDragon = firstDragon; }

    /**
     * 计算并填充 durationSeconds。
     */
    public void computeDuration() {
        this.durationSeconds = Math.max(0L, (killTime - respawnTime) / 1000L);
    }
}
