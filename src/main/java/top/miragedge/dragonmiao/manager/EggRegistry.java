package top.miragedge.dragonmiao.manager;

import top.miragedge.dragonmiao.config.DragonMiaoConfig;
import top.miragedge.dragonmiao.data.DragonDataStore;

/**
 * 龙蛋编号注册表。
 * <p>
 * 维护全服唯一的龙蛋计数器。前 N 枚蛋 (默认 10) 分配带 lore 的特殊编号 (1-N),
 * 之后返回 0 表示普通蛋 (无特殊 lore)。
 * <p>
 * 注意: eggIndex 是全服共享的, 跨世界连续编号。
 */
public final class EggRegistry {

    private final DragonDataStore store;
    private final DragonMiaoConfig config;

    public EggRegistry(DragonDataStore store, DragonMiaoConfig config) {
        this.store = store;
        this.config = config;
    }

    /**
     * 分配新的龙蛋编号。
     * <ul>
     *   <li>全局蛋计数 +1</li>
     *   <li>调用方所在世界蛋计数 +1</li>
     *   <li>若新计数 &lt;= specialEggCount, 返回新计数 (1-N, 带 lore)</li>
     *   <li>否则返回 0 (普通蛋)</li>
     * </ul>
     *
     * @param worldName 用于累加世界级蛋数
     * @return eggIndex (1-N 特殊 / 0 普通)
     */
    public int assignEggIndex(String worldName) {
        int newGlobalEgg;
        store.beginBatch();
        try {
            newGlobalEgg = store.getGlobalEggCounter() + 1;
            store.setGlobalEggCounter(newGlobalEgg);

            int newWorldEgg = store.getWorldEggCounter(worldName) + 1;
            store.setWorldEggCounter(worldName, newWorldEgg);
        } finally {
            store.commitBatch();
        }

        int specialCount = config.getSpecialEggCount();
        if (specialCount > 0 && newGlobalEgg <= specialCount) {
            return newGlobalEgg;
        }
        return 0;
    }

    /**
     * 全服当前蛋数。
     */
    public int getGlobalEggCount() {
        return store.getGlobalEggCounter();
    }

    /**
     * 指定世界产蛋数。
     */
    public int getWorldEggCount(String worldName) {
        return store.getWorldEggCounter(worldName);
    }
}
