#!/usr/bin/env python3
"""
DragonMiao v1 → v2 数据迁移脚本
用法:  python3 migrate_dragonmiao.py <data.yml路径> [--egg-count 20] [--first-killer 玩家名]

在服务器上:  cd /mnt/miragedge/MainServer/plugins/DragonMiao/
先备份:      cp data.yml data.yml.v1_backup
再运行:      python3 migrate_dragonmiao.py data.yml --first-killer Nmpaha

脚本做了:
1. 备份原文件为 data.yml.v1_backup
2. 设置 data-version: 2
3. 按 (globalIndex, killTime) 排序全部击杀记录
4. 前 N 条 (默认 20) → egg-index=1..N, claimed=false (可认领)
   其余 → egg-index=0, claimed=true (普通蛋)
5. 如果指定 --first-killer, 把第 1 条记录的 killer 改为该名字
6. 修正 global-dragon-counter ≥ 记录条数/最大编号
7. 写入新 data.yml
"""

import sys, os, shutil, time, yaml
from collections import OrderedDict

def migrate(path, egg_count, first_killer):
    # 备份
    bak = path + ".v1_backup"
    if not os.path.exists(bak):
        shutil.copy2(path, bak)
        print(f"[备份] → {bak}")

    with open(path, "r", encoding="utf-8") as f:
        data = yaml.safe_load(f) or {}

    # 收集全部记录 (w,k 单独存, 不污染 entry)
    records = []  # (world, key, entry)
    worlds = data.get("records", {})
    for w, recs in worlds.items():
        if not isinstance(recs, dict):
            continue
        for k, entry in recs.items():
            if not isinstance(entry, dict):
                continue
            records.append((w, k, entry))

    # 排序
    records.sort(key=lambda x: (
        x[2].get("dragon-index", 0) if x[2].get("dragon-index", 0) > 0 else float('inf'),
        x[2].get("kill-time", 0)
    ))

    # 编号
    for i, (w, k, entry) in enumerate(records):
        rank = i + 1
        if rank <= egg_count:
            entry["egg-index"] = rank
            entry["claimed"] = False
        else:
            entry["egg-index"] = 0
            entry["claimed"] = True

    # 可选: 第一条记录 killer 改为指定名字
    # 注意: 同时清空 killer-uuid —— 插件认领按 UUID 排他匹配,
    # 若不清空, 该 UUID 对应的原玩家才能认领, Nmpaha 反而无法认领此编号蛋
    if first_killer and records:
        _w, _k, first = records[0]
        first["killer"] = first_killer
        if "killer-uuid" in first:
            first["killer-uuid"] = None
        print(f"[设定] 第1条龙击杀者 → {first_killer} (已清空 killer-uuid, 认领走名字匹配)")

    # 修正全局龙数
    max_idx = max((r[2].get("dragon-index", 0) for r in records), default=0)
    counter = data.get("global-dragon-counter", 0)
    floor = max(len(records), max_idx)
    if counter < floor:
        data["global-dragon-counter"] = floor
        print(f"[修正] 全局龙数 {counter} → {floor}")

    data["data-version"] = 2

    # 写回
    with open(path, "w", encoding="utf-8") as f:
        yaml.dump(data, f, allow_unicode=True, default_flow_style=False)
    print(f"[完成] 已迁移到 data-version=2, 前 {min(egg_count, len(records))} 条已编号可认领")

if __name__ == "__main__":
    if len(sys.argv) < 2:
        print("用法: python3 migrate_dragonmiao.py <data.yml路径> [--egg-count N] [--first-killer 名字]")
        sys.exit(1)
    path = sys.argv[1]
    egg_count = 20
    first_killer = None
    for i, a in enumerate(sys.argv):
        if a == "--egg-count" and i + 1 < len(sys.argv):
            egg_count = int(sys.argv[i + 1])
        if a == "--first-killer" and i + 1 < len(sys.argv):
            first_killer = sys.argv[i + 1]
    migrate(path, egg_count, first_killer)