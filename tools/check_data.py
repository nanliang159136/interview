# -*- coding: utf-8 -*-
"""题库格式校验：字段、类型、字数、ID 规则、数量分布。仅用标准库。"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
# 支持传入自定义路径（方便先用假数据试跑，不污染正式题库）
PATH = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "data", "questions.json")

FIELDS = {"id", "position", "category", "tags", "difficulty", "question",
          "key_points", "follow_ups", "good_answer"}
TOP_FIELDS = {"version", "updated_at", "questions"}
FOCUS = {
    "java-backend": ["Java 基础", "并发与线程池", "JVM", "Spring", "MySQL", "Redis", "系统设计"],
    "web-frontend": ["HTML/CSS", "JavaScript 核心", "浏览器渲染", "网络与缓存",
                     "框架原理", "工程化", "性能优化"],
    "qa-test": ["测试基础", "用例设计", "接口测试", "自动化与单元测试",
                "数据库与SQL", "性能测试", "缺陷与流程"],
    "data-dev": ["SQL 与优化", "数据建模", "Python 数据处理", "数仓与ETL",
                 "数据质量", "业务与指标", "大数据基础"],
}
CAT_BY_LETTER = {"T": "技术知识", "P": "项目经历深挖", "S": "场景题", "B": "行为题"}
ROLE_BY_PREFIX = {"JB": "java-backend", "FE": "web-frontend",
                  "TD": "qa-test", "DA": "data-dev"}

# 已交付岗位：必须满足下面的数量下限，缺一题就报错
DELIVERED_POSITIONS = ("java-backend", "web-frontend")
# 扩充中岗位：没有题时只提醒（还没开工），一旦有题就按同样的下限严格检查
PLANNED_POSITIONS = ("qa-test", "data-dev")

# 每个岗位的目标配额：技术 / 项目深挖 / 场景 / 行为
TARGET_PER_POSITION = {"技术知识": 20, "项目经历深挖": 10, "场景题": 6, "行为题": 4}
# web-frontend 额外补 5 题：原 6 个方向 + 新增「性能优化」，按任务卡建议取上限
# （技术知识 3 道 + 场景题 2 道）→ web 的配额变成 23 / 10 / 8 / 4，共 45 题
EXTRA_PER_POSITION = {"web-frontend": {"技术知识": 3, "场景题": 2}}
EXPECT = {(pos, cat): n + EXTRA_PER_POSITION.get(pos, {}).get(cat, 0)
          for pos in FOCUS for cat, n in TARGET_PER_POSITION.items()}

# 新岗位方向配额（tags 逐字对齐，任务卡 2.4 / 3.4 要求）：每个方向的题目数必须精确匹配
DIRECTION_QUOTA = {
    "qa-test": {"测试基础": 6, "用例设计": 6, "接口测试": 6, "自动化与单元测试": 6,
                "数据库与SQL": 6, "性能测试": 5, "缺陷与流程": 5},
    "data-dev": {"SQL 与优化": 6, "数据建模": 6, "Python 数据处理": 6, "数仓与ETL": 6,
                 "数据质量": 6, "业务与指标": 5, "大数据基础": 5},
}

# 难度分布配额：四岗核心 40 题均为 1 级 7 / 2 级 12 / 3 级 21；
# web-frontend 额外 5 道「性能优化」题（2 中 3 难）另计，所以它总计 1级7 / 2级14 / 3级24
DIFFICULTY_QUOTA = {
    "java-backend": {1: 7, 2: 12, 3: 21},
    "web-frontend": {1: 7, 2: 14, 3: 24},
    "qa-test": {1: 7, 2: 12, 3: 21},
    "data-dev": {1: 7, 2: 12, 3: 21},
}

# 全部交付后的总题数目标：java 40 + web 45 + qa-test 40 + data-dev 40 = 165；达到之前只提示，不报错，避免扩充期间每次都红
TARGET_TOTAL = sum(EXPECT.values())

errors = []
warns = []


def err(msg):
    errors.append(msg)


def main():
    if not os.path.exists(PATH):
        print("ERROR: 找不到 %s" % PATH)
        return 1

    with open(PATH, encoding="utf-8") as f:
        try:
            data = json.load(f)
        except json.JSONDecodeError as e:
            print("ERROR: JSON 语法错误: %s" % e)
            return 1

    if set(data.keys()) != TOP_FIELDS:
        err("顶层字段应严格为 %s，实际 %s" % (sorted(TOP_FIELDS), sorted(data.keys())))
    if data.get("version") != 1:
        err("version 应为整数 1（AGENTS.md 3.1 示例）")
    if not isinstance(data.get("updated_at"), str) or not data["updated_at"]:
        err("顶层缺少 updated_at 日期字符串")

    if "questions" not in data or not isinstance(data["questions"], list):
        err("顶层缺少 questions 数组")
        return report()

    qs = data["questions"]
    seen_ids = set()
    counts = {}
    focus_hit = {pos: 0 for pos in FOCUS}
    dir_count = {role: {} for role in DIRECTION_QUOTA}
    diff_count = {role: {1: 0, 2: 0, 3: 0} for role in DIFFICULTY_QUOTA}

    for i, q in enumerate(qs):
        tag = q.get("id", "#%d" % i)
        fields = set(q.keys())
        if fields != FIELDS:
            miss = FIELDS - fields
            extra = fields - FIELDS
            if miss:
                err("%s 缺少字段: %s" % (tag, sorted(miss)))
            if extra:
                err("%s 多余字段: %s" % (tag, sorted(extra)))

        qid = q.get("id", "")
        m = re.fullmatch(r"(JB|FE|TD|DA)-(T|P|S|B)-(\d{3})", qid)
        if not m:
            err("%s ID 格式不合法" % tag)
        else:
            if qid in seen_ids:
                err("%s ID 重复" % tag)
            seen_ids.add(qid)
            expected_role = ROLE_BY_PREFIX.get(m.group(1))
            if q.get("position") != expected_role:
                err("%s position 与 ID 前缀不一致（应为 %s）" % (tag, expected_role))
            if q.get("category") != CAT_BY_LETTER[m.group(2)]:
                err("%s category 与 ID 中段不一致" % tag)

        role = q.get("position")
        if role not in FOCUS:
            err("%s position 非法: %r" % (tag, role))
        if q.get("difficulty") not in (1, 2, 3):
            err("%s difficulty 必须是 1/2/3" % tag)

        tags = q.get("tags")
        if not isinstance(tags, list) or len(tags) < 1 or not all(isinstance(x, str) for x in tags):
            err("%s tags 必须是至少 1 条的字符串数组" % tag)
        else:
            if any(w in tags for w in FOCUS.get(role, [])):
                focus_hit[role] += 1
            else:
                err("%s tags 未命中岗位 focus 关键词" % tag)

        question = q.get("question", "")
        if not isinstance(question, str) or not question.strip():
            err("%s question 为空" % tag)
        if isinstance(question, str) and ("？" not in question and "?" not in question):
            err("%s question 不是问句（缺少问号）" % tag)

        kps = q.get("key_points")
        if not isinstance(kps, list) or not (3 <= len(kps) <= 5):
            err("%s key_points 应为 3~5 条，实际 %s" % (tag, len(kps) if isinstance(kps, list) else "非数组"))
        else:
            for kp in kps:
                if not isinstance(kp, str):
                    err("%s key_points 含非字符串" % tag)
                elif not (6 <= len(kp) <= 20):
                    err("%s key_point 字数越界(%d): %s" % (tag, len(kp), kp))

        fus = q.get("follow_ups")
        if not isinstance(fus, list) or not (1 <= len(fus) <= 2):
            err("%s follow_ups 应为 1~2 条" % tag)
        else:
            for fu in fus:
                if not isinstance(fu, str) or not fu.strip():
                    err("%s follow_up 为空或非法" % tag)

        ga = q.get("good_answer", "")
        if not isinstance(ga, str) or not (120 <= len(ga) <= 250):
            err("%s good_answer 字数应 120~250，实际 %d" % (tag, len(ga) if isinstance(ga, str) else -1))

        key = (role, q.get("category"))
        counts[key] = counts.get(key, 0) + 1
        # 新岗位按方向精确配额统计：取 tags 中命中该岗位方向的第一个作为主方向
        if role in DIRECTION_QUOTA and isinstance(tags, list):
            hit = [w for w in tags if w in DIRECTION_QUOTA[role]]
            if hit:
                d = hit[0]
                dir_count[role][d] = dir_count[role].get(d, 0) + 1
        if role in diff_count and q.get("difficulty") in (1, 2, 3):
            diff_count[role][q["difficulty"]] += 1

    # 数量分布
    if len(qs) < 80:
        err("总题数 %d < 80（现有两岗的底线）" % len(qs))
    elif len(qs) < TARGET_TOTAL:
        warns.append("总题数 %d，目标 %d（java-backend 40 / web-frontend 45 / qa-test 40 / data-dev 40），差额 %d 题"
                     % (len(qs), TARGET_TOTAL, TARGET_TOTAL - len(qs)))

    for (pos, cat), n in EXPECT.items():
        have = counts.get((pos, cat), 0)
        if have >= n:
            continue
        if pos in DELIVERED_POSITIONS:
            err("分布不足 %s-%s: %d < %d" % (pos, cat, have, n))
        elif counts.get((pos, "技术知识"), 0) + counts.get((pos, "项目经历深挖"), 0) \
                + counts.get((pos, "场景题"), 0) + counts.get((pos, "行为题"), 0) == 0:
            warns.append("%s 尚未交付（0 题），暂不检查配额" % pos)
            break
        else:
            err("分布不足 %s-%s: %d < %d" % (pos, cat, have, n))

    # 新岗位方向配额精确校验（任务卡 2.4 / 3.4：tags 逐字对齐方向）
    for role, quota in DIRECTION_QUOTA.items():
        for d, want in quota.items():
            got = dir_count[role].get(d, 0)
            if got != want:
                err("%s 方向 [%s] 题数 %d != 配额 %d" % (role, d, got, want))

    # 四岗难度分布校验（与测试开发/数据开发统一为 7/12/21，web 多 5 道性能题）
    for role, quota in DIFFICULTY_QUOTA.items():
        for level, want in quota.items():
            got = diff_count[role][level]
            if got != want:
                err("难度分布不符 %s 难度%d: %d != 配额 %d" % (role, level, got, want))

    # 同类中途递增检查
    for prefix in ("JB", "FE", "TD", "DA"):
        for letter in "TPSB":
            nums = sorted(int(m.group(3)) for q in qs
                          if (m := re.fullmatch(r"(JB|FE|TD|DA)-(T|P|S|B)-(\d{3})", q.get("id", "")))
                          and m.group(1) == prefix and m.group(2) == letter)
            if nums and nums != list(range(1, len(nums) + 1)):
                err("%s-%s 编号不连续: %s" % (prefix, letter, nums))

    return report(len(qs))


def report(count=None):
    print("=" * 56)
    print("题库校验结果")
    print("=" * 56)
    if errors:
        print("发现 %d 处格式错误：" % len(errors))
        for e in errors[:80]:
            print("  ✗", e)
        if len(errors) > 80:
            print("  ... 另有 %d 处" % (len(errors) - 80))
        return 1
    if count is not None:
        print("✓ 全部通过：共 %d 题" % count)
    else:
        print("✓ 全部通过")
    for w in warns:
        print("  · 提醒：%s" % w)
    return 0


if __name__ == "__main__":
    sys.exit(main())
