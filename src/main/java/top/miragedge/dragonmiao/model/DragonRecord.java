package top.miragedge.dragonmiao.model;

import java.util.UUID;

/**
 * 单条末影龙击杀记录 (持久化到 data.yml)。
 * <p>
 * 精简字段: 仅保留核心统计所需。
 * <ul>
 *   <li>globalIndex - 全服第 N 条龙 (跨世界累计)</li>
 *   <li>worldName - 所在世界名 (多末地支持, 仅用于记录归属)</li>
 *   <li>eggIndex - 对应蛋编号 (1-10=有 lore, 0=普通蛋)</li>
 *   <li>killTime - 击杀时间戳(ms)</li>
 * </ul>
 */
public class DragonRecord {

    private int globalIndex;
    private String killerName;
    private UUID killerUuid;
    private long killTime;
    private int eggIndex;
    private String worldName;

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

    public long getKillTime() { return killTime; }
    public void setKillTime(long killTime) { this.killTime = killTime; }

    public int getEggIndex() { return eggIndex; }
    public void setEggIndex(int eggIndex) { this.eggIndex = eggIndex; }

    public String getWorldName() { return worldName; }
    public void setWorldName(String worldName) { this.worldName = worldName; }
}
