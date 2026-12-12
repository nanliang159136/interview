# -*- coding: utf-8 -*-
"""题库格式校验：字段、类型、字数、ID 规则、数量分布。仅用标准库。"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PATH = os.path.join(ROOT, "data", "questions.json")

FIELDS = {"id", "position", "category", "tags", "difficulty", "question",
          "key_points", "follow_ups", "good_answer"}
TOP_FIELDS = {"version", "updated_at", "questions"}
FOCUS = {
    "java-backend": ["Java 基础", "并发与线程池", "JVM", "Spring", "MySQL", "Redis", "系统设计"],
    "web-frontend": ["HTML/CSS", "JavaScript 核心", "浏览器渲染", "网络与缓存", "框架原理", "工程化"],
}
CAT_BY_LETTER = {"T": "技术知识", "P": "项目经历深挖", "S": "场景题", "B": "行为题"}
EXPECT = {("java-backend", "技术知识"): 20, ("java-backend", "项目经历深挖"): 10,
          ("java-backend", "场景题"): 6, ("java-backend", "行为题"): 4,
          ("web-frontend", "技术知识"): 20, ("web-frontend", "项目经历深挖"): 10,
          ("web-frontend", "场景题"): 6, ("web-frontend", "行为题"): 4}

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
    focus_hit = {"java-backend": 0, "web-frontend": 0}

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
        m = re.fullmatch(r"(JB|FE)-(T|P|S|B)-(\d{3})", qid)
        if not m:
            err("%s ID 格式不合法" % tag)
        else:
            if qid in seen_ids:
                err("%s ID 重复" % tag)
            seen_ids.add(qid)
            if q.get("position") != ("java-backend" if m.group(1) == "JB" else "web-frontend"):
                err("%s position 与 ID 前缀不一致" % tag)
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

    # 数量分布
    if len(qs) < 80:
        err("总题数 %d < 80" % len(qs))
    for key, n in EXPECT.items():
        if counts.get(key, 0) < n:
            err("分布不足 %s: %d < %d" % (key, counts.get(key, 0), n))

    # 同类中途递增检查
    for prefix in ("JB", "WF"):
        for letter in "TPSB":
            nums = sorted(int(m.group(3)) for q in qs
                          if (m := re.fullmatch(r"(JB|FE)-(T|P|S|B)-(\d{3})", q.get("id", "")))
                          and m.group(1) == prefix and m.group(2) == letter)
            if nums != list(range(1, len(nums) + 1)):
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
    return 0


if __name__ == "__main__":
    sys.exit(main())
