# -*- coding: utf-8 -*-
"""抽题压力测试：模拟 40 个会话取题（四岗位各 10 个），验证同会话不重复、分布合理。
   抽题逻辑与 A 约定的 tags ∩ focus 命中一致，仅用于数据侧自检。"""
import json
import os
import random
from collections import Counter, defaultdict

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PATH = os.path.join(ROOT, "data", "questions.json")

FOCUS = {
    "java-backend": ["Java 基础", "并发与线程池", "JVM", "Spring", "MySQL", "Redis", "系统设计"],
    "web-frontend": ["HTML/CSS", "JavaScript 核心", "浏览器渲染", "网络与缓存", "框架原理", "工程化", "性能优化"],
    "qa-test": ["测试基础", "用例设计", "接口测试", "自动化与单元测试", "数据库与SQL", "性能测试", "缺陷与流程"],
    "data-dev": ["SQL 与优化", "数据建模", "Python 数据处理", "数仓与ETL", "数据质量", "业务与指标", "大数据基础"],
}
# 每个会话抽题配比：技术4 + 项目2 + 场景1 + 行为1 = 8 题
PLAN = [("技术知识", 4), ("项目经历深挖", 2), ("场景题", 1), ("行为题", 1)]
SESSIONS = 40

with open(PATH, encoding="utf-8") as f:
    qs = json.load(f)["questions"]

random.seed(20261212)
errors = []
used_global = Counter()                 # 题目被抽中的次数
cat_hits = Counter()                    # 类别命中分布
focus_hits = Counter()                  # focus 命中分布
repeat_in_session = 0

ROLES = list(FOCUS)

for s in range(SESSIONS):
    role = ROLES[s % len(ROLES)]
    pool = [q for q in qs if q["position"] == role]
    seen = set()                         # 同会话已抽过的题
    for cat, n in PLAN:
        cands = [q for q in pool if q["category"] == cat]
        # 按 tags ∩ focus 命中数优先，再随机打散，避免永远抽前几题
        # 命中数做轻微加权 + 随机，既偏向命中题又不至于每次都抽同一批
        def score(q):
            hit = len(set(q["tags"]) & set(FOCUS[role]))
            return hit * 0.3 + random.random()
        picked = sorted([q for q in cands if q["id"] not in seen], key=score, reverse=True)[:n]
        if len(picked) < n:
            errors.append("会话%d %s %s 候选不足" % (s, role, cat))
        for q in picked:
            if q["id"] in seen:
                repeat_in_session += 1
            seen.add(q["id"])
            used_global[q["id"]] += 1
            cat_hits[(role, cat)] += 1
            for w in set(q["tags"]) & set(FOCUS[role]):
                focus_hits[(role, w)] += 1

print("=" * 60)
print("抽题压力测试（%d 个会话，每会话 8 题）" % SESSIONS)
print("=" * 60)
if repeat_in_session:
    errors.append("同会话出现重复题 %d 次" % repeat_in_session)

print("一、类别分布（各会话合计）")
for role in FOCUS:
    for cat, _ in PLAN:
        print("  %-13s %-8s %d" % (role, cat, cat_hits[(role, cat)]))

print("二、focus 关键词命中分布（越均匀越好）")
for role, words in FOCUS.items():
    vals = [focus_hits[(role, w)] for w in words]
    print("  %-13s %s" % (role, dict((w, focus_hits[(role, w)]) for w in words)))
    if min(vals) == 0:
        errors.append("%s 有 focus 关键词从未被抽中" % role)
    if max(vals) > min(vals) * 6 and min(vals) > 0:
        errors.append("%s focus 分布过于倾斜(max=%d,min=%d)" % (role, max(vals), min(vals)))

print("三、题目覆盖度")
unique_used = len(used_global)
print("  被抽中过的题目数: %d / %d" % (unique_used, len(qs)))
top = used_global.most_common(5)
print("  被抽最多的 5 题: %s" % ", ".join("%s(%d)" % (k, v) for k, v in top))
if unique_used < len(qs) * 0.6:
    errors.append("题目覆盖度不足，仅 %d/%d 被抽中" % (unique_used, len(qs)))

if errors:
    print("\n✗ 发现 %d 处问题：" % len(errors))
    for e in errors[:30]:
        print("   ", e)
    raise SystemExit(1)
print("\n✓ 压力测试通过：同会话不重复，类别与 focus 分布合理，题目覆盖充分")
