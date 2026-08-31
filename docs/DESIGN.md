# DragonMiao 设计方案书

> 版本：v1.0 | 目标平台：Paper 1.21+ (Leaf) | 作者：FCelestial

---

> 提示: 本文档第 4 章之后为 v1 设计原文, 与当前 v2 实现部分不符 (如 Floodgate 分支、
> 复活广播、首龙计时等均已不在代码中), 具体以代码与第 0 章设计变更记录为准。

## 0. 设计变更记录 (v2 - 龙蛋编号重构)

> 起因: v1 在击杀时预分配编号并主动生成/操作龙蛋方块, 与 MiragEdge 龙战数据包
> 的蛋生成逻辑耦合, 导致「生成双倍蛋 / 编号不生效」, 开服至今无一枚编号蛋。

### v2 核心变更

| 项 | v1 (旧) | v2 (新) |
|----|---------|---------|
| 编号时机 | 击杀时预分配 + pending 队列 | 击杀者拾取龙蛋物品时认领 |
| 击杀时行为 | 找/放龙蛋方块 + 写 PDC + 粒子 | 完全不碰龙蛋 (数据包自行生成) |
| 编号来源 | 全局蛋计数器 | 击杀排名 (前 N 条龙 → 编号 1~N, config egg.special-egg-count, 默认 20) |
| 认领状态 | 无 | 每条记录独立 claimed 字段, 持久化 |
| 与数据包耦合 | 高 (蛋方块 PDC 转移依赖数据包行为) | 低 (只监听玩家拾取 + 已编号蛋的放置/破坏) |

### v2 设计要点

1. 拾取认领: PlayerAttemptPickupItemEvent 中, 拾取者若有未认领编号记录
   (前 10 条龙的击杀者本人), 认领最早一条, 把编号 + lore + PDC 直接写入物品后发放。
2. 历史兼容: 已有几十条击杀记录的 data.yml 在启动时自动迁移
   (data-version: 2) + 启动幂等编号同步 (syncEggIndexes): 按
   (globalIndex, killTime) 排序, 前 N 条置为未认领编号 1~N, 其余为普通蛋;
   每次启动/reload 重算, 兼容 special-egg-count 后续调整 (10→20 等),
   已认领的固化编号绝不触碰。
3. 同一玩家多龙: 每条击杀记录独立编号, 玩家拾取 i 枚蛋 → 认领 i 个编号
   (编号从小到大), 10 条之外的击杀不产生编号蛋。
4. 放置/掉落耐久: 编号永久绑定物品 PDC; 已编号蛋放置→破坏/下落→再拾取时
   通过 5 条转换路径转移绑定 (见 EggLifecycleListener), 编号不丢失。
   普通蛋不参与任何追踪。
5. 双倍蛋修复: 插件不再生成蛋, 只做「记录击杀 + 拾取编号」, 物理上排除双倍蛋。

### v2 补充说明 (第二轮审查后)

- 编号分配采用「最小空槽」: 已认领编号固定, 新认领取最小未占用编号
  (reset/空洞场景也不会与已认领编号重复)。
- 拾取认领语义: 一次拾取只认领 1 个编号 (即使拾取的是蛋堆, 其余普通蛋
  保留, 玩家再次拾取才认领下一个); 与「拾取 i 枚 → 认领 i 个」一致。
- 耐久边界: 服务器重启后处于方块态的编号蛋变普通蛋 (物品态不受影响);
  传送后落空中的蛋通过 FallingBlock 登记恢复编号。



---

## 目录

1. [参考项目分析](#1-参考项目分析)
2. [功能需求综述](#2-功能需求综述)
3. [技术架构](#3-技术架构)
4. [数据模型](#4-数据模型)
5. [核心事件流](#5-核心事件流)
6. [消息系统](#6-消息系统)
7. [物品设计](#7-物品设计)
8. [音效装饰](#8-音效装饰)
9. [配置文件设计](#9-配置文件设计)
10. [命令与权限](#10-命令与权限)
11. [迁移与兼容性](#11-迁移与兼容性)

---

## 1. 参考项目分析

### 1.1 EnderDragonTweaks (evs-dev)

**仓库**: https://github.com/evs-dev/EnderDragonTweaks

**可借鉴的设计**:

- **死亡检测方式**: 使用 `EntityDeathEvent` + `instanceof EnderDragon` + `World.Environment.THE_END` 三重校验，准确且轻量
- **延迟执行模式**: `new BukkitRunnable().runTaskLater()` 延迟 N tick 执行掉落逻辑，等待服务器正确处理原版死亡事件后再介入
- **参与者范围**: `Util.getPlayersInEndCentreRadius()` 限定末地中心区域玩家为战斗参与者
- **可开关功能模块**: 每个功能有独立 `isEnabled()` 控制，互不耦合
- **StatisticsManager**: 独立的统计系统，YAML 持久化，支持增量和覆盖

**需注意的不足**:
- 使用旧版 Bukkit API（`api-version: 1.16`），ItemStack 操作为旧式
- egg 掉落是概率性的（`chance` 配置），不是必掉
- 没有龙蛋物品 lore 系统
- 没有存活时间追踪
- 不支持 MiniMessage

### 1.2 DragonEggPlugin (Modrinth)

一个极简插件：检测龙死亡 → 按概率掉落龙蛋到玩家背包或地板上。

**可借鉴**: 简洁的监听器结构；掉落位置（传送门上方/玩家背包/地板）的逻辑。

**不足**: 功能过于单一，无统计/消息/时间追踪。

---

## 2. 功能需求综述

### 核心功能

| # | 功能 | 描述 |
|---|------|------|
| F1 | **龙蛋必掉** | 每次击杀末影龙，掉落 1 个龙蛋至传送门上方 |
| F2 | **前10蛋lore** | 全服前 10 个龙蛋添加渐变色 lore：击杀者、击杀时间、编号 |
| F3 | **复活广播** | 末影龙开始复活时，全服广播「第 N 只末影龙正在苏醒」 |
| F4 | **击杀广播** | 击杀时全服广播「XXX 击杀了服务器的第 N 只末影龙，存活 X 分 X 秒」 |
| F5 | **首龙兜底** | 首条龙无「复活时间」，存活时间从**第一名玩家进入末地**开始计算 |
| F6 | **兼容基岩** | Floodgate 玩家看到单色消息而非渐变色 |
| F7 | **音效装饰** | 关键消息附带合适的音效反馈 |

### 边界与约束

- **环境约束**: 仅 THE_END 世界的 EnderDragon 死亡事件被响应
- **服务器重启**: 龙蛋编号、击杀统计、时间线数据跨重启持久化
- **多世界末地**: 支持多 world/末地维度（如 BentoBox 岛屿末地），每个末地世界独立追踪
- **数据包兼容**: 不修改原版龙战机制，仅在事件层面追加逻辑

---

## 3. 技术架构

### 3.1 包结构

```
top.miragedge.dragonmiao
├── DragonMiao.java                  # 主类 (extends JavaPlugin)
├── config/
│   ├── DragonMiaoConfig.java        # 配置加载/保存 (YAML)
│   └── ConfigKeys.java              # 配置键常量
├── listener/
│   ├── DragonDeathListener.java     # 龙死亡事件监听
│   ├── DragonRespawnListener.java   # 龙复活事件监听
│   └── PlayerEndEnterListener.java  # 玩家进入末地监听（首龙计时）
├── manager/
│   ├── DragonTracker.java           # 龙生命周期追踪器
│   ├── EggRegistry.java             # 龙蛋编号注册表
│   └── BroadcastManager.java        # 消息广播管理（含 Floodgate 检测）
├── model/
│   ├── DragonRecord.java            # 单条龙的记录（杀者/编号/复活时间/击杀时间）
│   └── EggLore.java                 # 龙蛋 Lore 构建
├── command/
│   └── DragonMiaoCommand.java       # /dragonmiao 管理命令
├── util/
│   ├── MessageUtil.java             # MiniMessage + Floodgate 适配
│   ├── SoundUtil.java               # 音效工具
│   └── TimeUtil.java                # 时间格式化工具
└── data/
    └── DragonDataStore.java         # 数据持久化 (YAML/JSON)
```

### 3.2 依赖关系

```
DragonMiao
 ├── Paper API (编译时, Provided)
 ├── Floodgate API (编译时, Optional)
 └── Adventure API (Paper 内置)
```

- **Floodgate 为软依赖**: 通过 `plugin.yml` 的 `softdepend: [floodgate]` 声明，运行时通过反射/类检测判断 Floodgate 是否存在
- **Adventure/MiniMessage**: Paper 内置，无需额外依赖

### 3.3 plugin.yml

```yaml
name: DragonMiao
version: ${project.version}
main: top.miragedge.dragonmiao.DragonMiao
api-version: 1.21
folia-supported: false
softdepend: [floodgate]
authors: [FCelestial]
description: 龙蛋再生 & 击杀追踪系统

commands:
  dragonmiao:
    description: DragonMiao 管理命令
    usage: /dragonmiao <reload|stats|egg>
    permission: dragonmiao.admin

permissions:
  dragonmiao.admin:
    description: 管理员权限
    default: op
  dragonmiao.notify:
    description: 接收龙战广播
    default: true
```

---

## 4. 数据模型

### 4.1 全局数据 (data/global.yml)

```yaml
# 全服龙蛋编号计数器（跨世界唯一）
global-egg-counter: 0

# 全服龙击杀计数（跨世界累计）
global-dragon-counter: 0

# 各世界独立追踪
worlds:
  world_the_end:
    dragon-counter: 3           # 该世界的龙编号
    egg-counter: 3              # 该世界产出的蛋数
    first-player-enter-time: 1728000000  # 首个玩家进入末地的时间戳(ms)
    records:
      - dragon-index: 1         # 全服第1条龙
        killer: "Steve"
        kill-time: 1728001000
        respawn-time: 1727000000
        duration-seconds: 1000   # 存秒数，显示时格式化
        egg-index: 1            # 对应龙蛋编号(0=无特殊lore)
      - dragon-index: 2
        killer: "Alex"
        kill-time: 1728100000
        respawn-time: 1728050000
        duration-seconds: 50000
        egg-index: 2
```

### 4.2 内存模型

```java
public class DragonRecord {
    int globalIndex;            // 全服第 N 条
    String killerName;          // 击杀者
    UUID killerUuid;            // 击杀者 UUID
    long respawnTime;           // 复活开始时间戳(ms)，首龙=玩家首次进入末地时间
    long killTime;              // 击杀时间戳(ms)
    long durationSeconds;       // 存活秒数 killTime - respawnTime
    int eggIndex;               // 对应蛋编号 (1-10 有 lore, 0=11+)
    String worldName;           // 所在世界
}
```

### 4.3 运行时状态

```java
// DragonTracker 维护的运行时状态
Map<String, DragonState> worldState = new HashMap<>();

class DragonState {
    int worldDragonCounter;          // 该世界累计龙数
    int worldEggCounter;             // 该世界产出蛋数
    long currentRespawnStart;        // 当前这条龙的复活开始时间(0=未复活)
    boolean isAlive;                 // 当前是否有龙存活
    long firstPlayerEnterTime;       // 首龙兜底时间
    boolean hasRecordedFirstEnter;   // 是否已记录首次进入
}
```

---

## 5. 核心事件流

### 5.1 龙复活检测

**监听事件**: `EnderDragonChangePhaseEvent` + `CreatureSpawnEvent`

推荐方案——双路检测：

1. **主监听**: `EnderDragonChangePhaseEvent` 当龙进入 `HOVER` 阶段（Created/重生完成）
2. **备选/融合**: `EntityDamageEvent` 检测末地水晶被破坏触发的复活序列

**实现策略**:

```java
// 方案 A（推荐）- 监听 CreatureSpawnEvent 过滤 EnderDragon
@EventHandler(priority = EventPriority.MONITOR)
public void onDragonSpawn(CreatureSpawnEvent event) {
    if (!(event.getEntity() instanceof EnderDragon)) return;
    if (event.getSpawnReason() != SpawnReason.COMMAND
        && event.getSpawnReason() != SpawnReason.NATURAL
        && event.getSpawnReason() != SpawnReason.SPAWNER_EGG) return;
    
    World endWorld = event.getEntity().getWorld();
    // 确保是末地
    if (endWorld.getEnvironment() != Environment.THE_END) return;
    
    // 记录复活开始时间（实际是"龙已生成"的时间点）
    DragonRecord record = tracker.onDragonRespawn(endWorld);
    broadcastManager.broadcastRespawn(record);
    SoundUtil.playDragonRespawnSound(endWorld);
}
```

**复活检测备选方案**: 当玩家放置末影水晶在传送门上时，Minecraft 内部调用 `initiateRespawn()`。可以监听 `DragonBattle.getRespawnPhase()` 的变化，但此 API 较为底层。

**复活广播时机**: 龙实际生成时广播 → `CreatureSpawnEvent` 最准确

### 5.2 龙死亡检测

```java
@EventHandler(priority = EventPriority.HIGHEST)
public void onEnderDragonDeath(EntityDeathEvent event) {
    if (!(event.getEntity() instanceof EnderDragon dragon)) return;
    World world = dragon.getWorld();
    if (world.getEnvironment() != Environment.THE_END) return;
    
    // 延迟 1 tick，等原版流程结束
    Bukkit.getScheduler().runTask(plugin, () -> {
        // 1. 获取击杀者
        Player killer = dragon.getKiller();
        
        // 2. 创建记录
        DragonRecord record = tracker.onDragonKilled(world, killer);
        
        // 3. 生成龙蛋
        spawnDragonEgg(world, record);
        
        // 4. 广播击杀消息
        broadcastManager.broadcastKill(record);
        SoundUtil.playDragonKillSound(world);
        
        // 5. 更新统计
        dataStore.saveRecord(record);
    });
}
```

### 5.3 龙蛋生成

```java
private void spawnDragonEgg(World world, DragonRecord record) {
    Location portalLoc = world.getEnderDragonBattle().getEndPortalLocation();
    Location eggLoc = findEggDropLocation(portalLoc);
    
    // 使用 Item 实体掉落（而非设置方块，避免阻塞）
    ItemStack egg = createDragonEgg(record);
    world.dropItemNaturally(eggLoc, egg);
    
    // 粒子特效
    world.spawnParticle(Particle.DRAGON_BREATH, eggLoc, 50, 1, 1, 1, 0.1);
}

private Location findEggDropLocation(Location portalCenter) {
    // 从传送门中心向上搜索空气方块
    Location search = portalCenter.clone();
    for (int y = portalCenter.getBlockY(); y < portalCenter.getWorld().getMaxHeight(); y++) {
        search.setY(y);
        if (search.getBlock().getType().isAir()) return search;
    }
    return portalCenter.add(0, 1, 0); // 兜底
}
```

### 5.4 首龙兜底逻辑

```java
@EventHandler
public void onPlayerEnterEnd(PlayerChangedWorldEvent event) {
    if (event.getTo().getEnvironment() != Environment.THE_END) return;
    if (event.getFrom().getEnvironment() == Environment.THE_END) return; // 同维度传送门进出不算
    
    World endWorld = event.getTo();
    DragonState state = tracker.getWorldState(endWorld);
    
    // 只有第一次进入且龙尚未被击杀过时记录
    if (!state.hasRecordedFirstEnter && !state.isAlive
        && state.worldDragonCounter == 0) {
        state.firstPlayerEnterTime = System.currentTimeMillis();
        state.hasRecordedFirstEnter = true;
        tracker.saveWorldState(endWorld);
    }
}
```

---

## 6. 消息系统

### 6.1 分层策略

| 玩家类型 | 消息渲染方式 | 说明 |
|----------|-------------|------|
| Java 版 | MiniMessage 渐变色 `<gradient:#c084fc:#8b5cf6>` | Paper 原生支持 |
| Bedrock (Floodgate) | 纯色 `§d`（浅紫） | 单色兼容 |

### 6.2 Floodgate 检测

```java
public class MessageUtil {
    
    // 软依赖 Floodgate API - 无 Floodgate 时所有玩家均为 Java
    private static boolean floodgateAvailable = false;
    
    public static void init() {
        try {
            Class.forName("org.geysermc.floodgate.api.FloodgateApi");
            floodgateAvailable = true;
        } catch (ClassNotFoundException e) {
            floodgateAvailable = false;
        }
    }
    
    public static boolean isBedrockPlayer(Player player) {
        if (!floodgateAvailable) return false;
        return FloodgateApi.getInstance().isFloodgatePlayer(player.getUniqueId());
    }
    
    /**
     * 根据玩家类型返回合适的消息组件
     * Java: MiniMessage 渐变色
     * Bedrock: 纯色 §d
     */
    public static Component resolve(Player player, String miniMessageGradient, String bedrockSingleColor) {
        if (isBedrockPlayer(player)) {
            // Bedrock 用 § 格式
            return Component.text(bedrockSingleColor);
        }
        return MiniMessage.miniMessage().deserialize(miniMessageGradient);
    }
}
```

### 6.3 消息模板

所有消息模板在 `config.yml` 中配置，以下是默认值：

#### 复活广播

**JE MiniMessage**:
```yaml
respawn-broadcast:
  je: "<gradient:#c084fc:#a855f7><bold>✦ 第 %dragon_index% 只末影龙正在苏醒...</bold></gradient>"
  be: "§5§l✦ 第 %dragon_index% 只末影龙正在苏醒..."
  sound: ENTITY_ENDER_DRAGON_GROWL
  sound-volume: 1.0
  sound-pitch: 0.8
```

#### 击杀广播

```yaml
kill-broadcast:
  je: "<gradient:#c084fc:#a855f7><bold>✦ %killer%</bold> <white>击杀了服务器的</white> <bold>第 %dragon_index% 只</bold> <white>末影龙</white></gradient>\n<dark_purple>└ 存活时间: <gold>%duration%</gold></dark_purple>"
  be: "§5✦ §f%killer% §5击杀了服务器的第 %dragon_index% 只末影龙\n§5└ 存活时间: §e%duration%"
  sound: ENTITY_ENDER_DRAGON_DEATH
  sound-volume: 1.0
  sound-pitch: 1.0
```

### 6.4 广播方法

```java
public void broadcastKill(DragonRecord record) {
    String durationStr = TimeUtil.formatDuration(record.durationSeconds);
    String indexStr = String.valueOf(record.globalIndex);
    String killerName = record.killerName != null ? record.killerName : "???";
    
    String jeMsg = config.getKillJeMessage()
        .replace("%killer%", killerName)
        .replace("%dragon_index%", indexStr)
        .replace("%duration%", durationStr);
    
    String beMsg = config.getKillBeMessage()
        .replace("%killer%", killerName)
        .replace("%dragon_index%", indexStr)
        .replace("%duration%", durationStr);
    
    Sound sound = config.getKillSound();
    
    for (Player player : Bukkit.getOnlinePlayers()) {
        if (!player.hasPermission("dragonmiao.notify")) continue;
        
        Component component;
        if (MessageUtil.isBedrockPlayer(player)) {
            component = Component.text(beMsg);
        } else {
            component = MiniMessage.miniMessage().deserialize(jeMsg);
        }
        
        player.sendMessage(component);
        player.playSound(player.getLocation(), sound, 1.0f, 1.0f);
    }
}
```

---

## 7. 物品设计

### 7.1 普通龙蛋 (11+)

仅掉落原版龙蛋，无额外 lore。

### 7.2 编号龙蛋 (1-10)

使用 Paper Data Component API 添加 lore（1.21+ 推荐方式）：

```java
public ItemStack createDragonEgg(DragonRecord record) {
    ItemStack egg = new ItemStack(Material.DRAGON_EGG);
    
    if (record.eggIndex >= 1 && record.eggIndex <= 10) {
        // 构建 lore - Server 不发送给特定玩家时使用统一格式
        List<Component> lore = buildLoreWithBothFormats(record);
        egg.setData(DataComponentTypes.LORE, ItemLore.lore(lore).build());
    }
    
    return egg;
}

private List<Component> buildLoreWithBothFormats(DragonRecord record) {
    List<Component> lore = new ArrayList<>();
    
    // 纯文本格式（Floodgate 兼容，Fallback）
    String beLore1 = "§d✦ 服务器第 " + record.eggIndex + " 枚龙蛋 ✦";
    String beLore2 = "§7击杀者: §f" + record.killerName;
    String beLore3 = "§7时  间: §f" + TimeUtil.formatTimestamp(record.killTime);
    
    // MiniMessage 格式（Java 版展示）
    String jeLore1 = "<gradient:#c084fc:#8b5cf6>✦ 服务器第 " + record.eggIndex + " 枚龙蛋 ✦</gradient>";
    String jeLore2 = "<gray>击杀者: <white>" + record.killerName + "</white></gray>";
    String jeLore3 = "<gray>时  间: <white>" + TimeUtil.formatTimestamp(record.killTime) + "</white></gray>";
    
    // 策略：lore 使用 MiniMessage 格式，Bedrock 端会忽略格式标签显示纯文本
    // Adventure 的 MiniMessage 格式不会在 Bedrock 端产生乱码
    // Geyser 会尝试转换 Adventure Component，不支持 gradient 时 fallback 到纯文本颜色
    // 所以使用 MiniMessage，不额外处理 Floodgate
    lore.add(MiniMessage.miniMessage().deserialize(jeLore1));
    lore.add(MiniMessage.miniMessage().deserialize(jeLore2));
    lore.add(MiniMessage.miniMessage().deserialize(jeLore3));
    
    return lore;
}
```

> **设计决策说明**：龙蛋 lore 直接使用 MiniMessage 格式，不额外做 Floodgate 分支处理。因为 Geyser 在转换 Adventure Component 到 Bedrock 协议时，对不支持的格式（如 gradient）会自动 fallback 到纯文本颜色。此处设计：
> - `<gradient:...>` 在 Java 端显示渐变色
> - `<gray>`/`<white>` 标签在 Bedrock 端会被 Geyser 转为对应的 Bedrock 颜色码
> - 纯文本内容始终可读，格式标签不会导致乱码

### 7.3 物品展示效果示意

**Java 版** (MiniMessage gradient):
```
✦ 服务器第 3 枚龙蛋 ✦    ← 渐变色(#c084fc→#8b5cf6)
击杀者: Steve            ← 灰色
时  间: 2026-07-29 14:30 ← 灰色
```

**Bedrock 版** (Geyser fallback):
```
§d✦ 服务器第 3 枚龙蛋 ✦    ← 浅紫
§7击杀者: §fSteve          ← 灰+白
§7时  间: §f2026-07-29 14:30
```

---

## 8. 音效装饰

### 8.1 音效清单

| 事件 | 音效 | 音量 | 音调 | 说明 |
|------|------|------|------|------|
| 龙复活广播 | `ENTITY_ENDER_DRAGON_GROWL` | 1.0 | 0.8 | 低沉龙吟，营造压迫感 |
| 龙击杀广播 | `ENTITY_ENDER_DRAGON_DEATH` | 1.0 | 1.0 | 龙死亡原声 |
| 龙蛋掉落 | `ENTITY_ITEM_PICKUP` | 0.5 | 1.5 | 清脆拾取音（非玩家拾取，是掉落提示）|
| 龙蛋 lore 预览 | `BLOCK_END_PORTAL_FRAME_FILL` | 0.6 | 1.2 | 神秘感 |
| 管理员重载 | `BLOCK_NOTE_BLOCK_PLING` | 1.0 | 2.0 | 确认反馈 |

### 8.2 音效播放位置

- 广播音效：全服每位在线玩家各自播放（不依赖世界位置）
- 龙蛋掉落粒子 + 音效：在末地掉落点播放，现场玩家可感知

```java
public class SoundUtil {
    
    public static void playGlobalSound(Sound sound, float volume, float pitch) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.playSound(player.getLocation(), sound, volume, pitch);
        }
    }
    
    public static void playDragonRespawnSound() {
        playGlobalSound(Sound.ENTITY_ENDER_DRAGON_GROWL, 1.0f, 0.8f);
    }
    
    public static void playDragonKillSound() {
        playGlobalSound(Sound.ENTITY_ENDER_DRAGON_DEATH, 1.0f, 1.0f);
    }
    
    public static void playEggDropSound(Location location) {
        location.getWorld().playSound(location, Sound.ENTITY_ITEM_PICKUP, 0.5f, 1.5f);
    }
}
```

---

## 9. 配置文件设计

### 9.1 config.yml

```yaml
# DragonMiao 配置文件
# MiniMessage 格式参考: https://docs.advntr.dev/minimessage/format.html

# 是否启用插件
enabled: true

# === 龙蛋设置 ===
egg:
  # 每次击杀掉落龙蛋数量
  drop-amount: 1
  
  # 带有特殊 lore 的龙蛋数量（前 N 个）
  special-egg-count: 10
  
  # 龙蛋名称 (JE MiniMessage / BE 纯色)
  special-egg-name:
    je: "<gradient:#c084fc:#a855f7><bold>✦ 星辉龙蛋 ✦</bold></gradient>"
    be: "§5§l✦ 星辉龙蛋 ✦"

# === 消息设置 ===
messages:
  respawn:
    je: "<gradient:#c084fc:#a855f7><bold>✦ 第 %dragon_index% 只末影龙正在苏醒...</bold></gradient>"
    be: "§5§l✦ 第 %dragon_index% 只末影龙正在苏醒..."
  kill:
    je: "<gradient:#c084fc:#a855f7><bold>✦ %killer%</bold> <white>击杀了服务器的</white> <bold>第 %dragon_index% 只</bold> <white>末影龙</white></gradient>\n<dark_purple>└ 存活时间: <gold>%duration%</gold></dark_purple>"
    be: "§5✦ §f%killer% §5击杀了服务器的第 %dragon_index% 只末影龙\n§5└ 存活时间: §e%duration%"
  # 首条龙特殊消息（%first_player% = 首个进入末地的玩家）
  first-dragon:
    je: "<gradient:#c084fc:#a855f7><bold>✦ 首龙诞生！</bold> <white>自从</white> <aqua>%first_player%</aqua> <white>踏入末地已过去</white> <gold>%duration%</gold></gradient>"
    be: "§5✦ 首龙诞生！§7自从§b%first_player%§7踏入末地已过去§e%duration%"

# === 音效设置 ===
sounds:
  respawn:
    sound: "ENTITY_ENDER_DRAGON_GROWL"
    volume: 1.0
    pitch: 0.8
  kill:
    sound: "ENTITY_ENDER_DRAGON_DEATH"
    volume: 1.0
    pitch: 1.0

# === 数据存储 ===
storage:
  # 数据文件路径 (相对于插件数据文件夹)
  file: "data.yml"
```

### 9.2 占位符列表

| 占位符 | 适用消息 | 说明 |
|--------|----------|------|
| `%dragon_index%` | 复活/击杀 | 全服第 N 条龙 |
| `%killer%` | 击杀 | 击杀者名称 |
| `%duration%` | 击杀/首龙 | 格式化存活时间如 "3分12秒" |
| `%first_player%` | 首龙 | 首个进入末地玩家名称 |
| `%egg_index%` | - | 该蛋编号（非消息占位符，lore 中用）|

---

## 10. 命令与权限

### 10.1 命令

| 命令 | 权限 | 描述 |
|------|------|------|
| `/dragonmiao reload` | `dragonmiao.admin` | 重载配置 |
| `/dragonmiao stats [world]` | `dragonmiao.admin` | 查看指定(或当前)世界统计 |
| `/dragonmiao egg [index]` | `dragonmiao.admin` | 获取指定编号的龙蛋(调试用) |
| `/dragonmiao reset <world>` | `dragonmiao.admin` | 重置指定世界的数据（需二次确认）|

### 10.2 权限节点

```yaml
permissions:
  dragonmiao.admin:
    description: 管理员权限
    default: op
  dragonmiao.notify:
    description: 接收龙战广播
    default: true
  dragonmiao.stats:
    description: 查看龙战统计
    default: true
```

---

## 11. 迁移与兼容性

### 11.1 跨重启持久化

- 所有追踪数据存储到 `data.yml`
- 每次龙击杀后即时写入
- 启动时全量加载到内存
- 写操作使用 `BukkitRunnable.runTaskAsynchronously` 避免 IO 阻塞主线程

### 11.2 多世界末地

- 每个末地世界独立追踪 `worldDragonCounter` 和 `worldEggCounter`
- **全局编号** (`globalDragonCounter` / `globalEggCounter`) 跨世界共享
- 即：世界 A 的第 5 条龙和世界 B 的第 3 条龙，全局编号分别是 5 和 8

### 11.3 数据包兼容

- 不修改原版 `DragonBattle` 状态
- 不干涉 `EnderDragon` 的实体行为
- 所有逻辑为纯事件监听 + 物品操作
- 与末地龙战数据包完全兼容

### 11.4 旧数据迁移

首次加载时：
- 若 `global-dragon-counter = 0` 且检测到世界龙战 `hasBeenPreviouslyKilled() = true`，则自动初始化计数器为 1
- 若 `global-egg-counter = 0` 且检测到末地传送门上方有龙蛋掉落，则已有 1 枚蛋被消耗

---

## 附录 A：参考文档

- [PaperMC 1.21 API - EnderDragonChangePhaseEvent](https://jd.papermc.io/paper/1.21/io/papermc/paper/event/entity/EnderDragonChangePhaseEvent.html)
- [PaperMC 1.21 API - DragonBattle](https://jd.papermc.io/paper/1.21/org/bukkit/boss/DragonBattle.html)
- [PaperMC Docs - Component API (MiniMessage)](https://docs.papermc.io/paper/dev/component-api/introduction)
- [PaperMC Docs - Data Component API](https://docs.papermc.io/paper/dev/data-component-api)
- [Floodgate API - FloodgatePlayer](https://github.com/GeyserMC/Floodgate/blob/master/api/src/main/java/org/geysermc/floodgate/api/player/FloodgatePlayer.java)
- [EnderDragonTweaks - Reference Implementation](https://github.com/evs-dev/EnderDragonTweaks)

## 附录 B：实现注意事项（给 GLM 5.2）

1. **pom.xml**: Paper API `1.21.4-R0.1-SNAPSHOT`，Maven 构建。Floodgate API 为 optional + provided。
2. **Floodgate 软依赖**: 用 `Class.forName` 检测 + `@Nullable` 处理，不可直接 import FloodgateApi。
3. **Component API**: 使用 Paper 内置 Adventure，不要额外引入 net.kyori 库。
4. **数据组件**: 1.21+ 用 `ItemStack#setData(DataComponentTypes.LORE, ...)`，不要用 `ItemMeta#setLore()`。
5. **龙蛋掉落**: dropItemNaturally 而非 setBlock，避免方块更新问题。
6. **延迟执行**: 死亡事件后 `runTask(plugin, 1L)` 等 1 tick，确保原版龙死亡动画完成。
7. **线程安全**: 数据写入异步，读取同步。`data.yml` 操作使用 `FileConfiguration` + `save()` 在异步线程调用。