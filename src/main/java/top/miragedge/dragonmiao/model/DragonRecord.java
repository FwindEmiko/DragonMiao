package top.miragedge.dragonmiao.model;

import java.util.UUID;

/**
 * 单条末影龙击杀记录 (持久化到 data.yml)。
 * <p>
 * v2 设计 (龙蛋编号 = 拾取时认领):
 * <ul>
 *   <li>globalIndex - 全服第 N 条龙 (跨世界累计)</li>
 *   <li>worldName - 所在世界名 (多末地支持)</li>
 *   <li>eggIndex - 对应蛋编号 (1-N 有 lore, 0=普通蛋)。
 *       击杀后即按击杀排名确定, 但只有被击杀者「拾取龙蛋」认领后才真正产出编号蛋</li>
 *   <li>claimed - 该编号是否已被击杀者认领 (认领一次后不可重复)</li>
 *   <li>killTime - 击杀时间戳(ms)</li>
 *   <li>storageKey - 运行时定位用的存储路径 (world.key), 不持久化</li>
 * </ul>
 */
public class DragonRecord {

    private int globalIndex;
    private String killerName;
    private UUID killerUuid;
    private long killTime;
    private int eggIndex;
    private String worldName;

    /** 编号是否已被认领 (持久化)。 */
    private boolean claimed;

    /** 运行时定位 (records.&lt;world&gt;.&lt;key&gt;), 不持久化。 */
    private String storageKey;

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

    public boolean isClaimed() { return claimed; }
    public void setClaimed(boolean claimed) { this.claimed = claimed; }

    public String getStorageKey() { return storageKey; }
    public void setStorageKey(String storageKey) { this.storageKey = storageKey; }
}
