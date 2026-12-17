# -*- coding: utf-8 -*-
"""B → A 契约对齐自检：模拟 A 读取题库、解析 frontmatter、按 ## 切块做关键词检索。

对应 AGENTS.md 3.1/3.2 与《接口对齐检查清单》第 1、2 节；不使用 yaml / 分词库。
"""
import json
import os
import re
from collections import Counter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
QPATH = os.path.join(ROOT, "data", "questions.json")
KB = os.path.join(ROOT, "knowledge_base")
SECTIONS = ["核心概念", "校招常见提问", "答题要点", "优秀回答范例", "常见错误回答"]

errors = []


def load_questions():
    with open(QPATH, encoding="utf-8") as f:
        d = json.load(f)
    if set(d.keys()) != {"version", "updated_at", "questions"}:
        errors.append("题库顶层字段不符合契约")
    qs = d["questions"]
    fields = {"id", "position", "category", "difficulty", "question",
              "key_points", "follow_ups", "good_answer", "tags"}
    for q in qs:
        if set(q.keys()) != fields:
            errors.append("%s 字段不符合契约" % q.get("id"))
        if q.get("position") not in ("java-backend", "web-frontend", "qa-test", "data-dev"):
            errors.append("%s position 非法" % q.get("id"))
        if not isinstance(q.get("key_points"), list):
            errors.append("%s key_points 不是数组" % q.get("id"))
        if isinstance(q.get("difficulty"), bool) or not isinstance(q.get("difficulty"), int):
            errors.append("%s difficulty 不是整数" % q.get("id"))
    return qs


def parse_fm(text):
    m = re.match(r"\A---\n(.*?)\n---\n", text, re.S)
    if not m:
        return {}
    fields = {}
    for line in m.group(1).splitlines():
        if ":" in line:
            k, v = line.split(":", 1)
            fields[k.strip()] = v.strip()
    return fields


def load_chunks(position):
    """按 A 的方式：扫目录 → 只读简单 frontmatter → 按 ## 切块。"""
    folder = os.path.join(KB, position)
    chunks = []
    for name in sorted(os.listdir(folder)):
        if not name.endswith(".md"):
            continue
        with open(os.path.join(folder, name), encoding="utf-8") as f:
            text = f.read()
        fm = parse_fm(text)
        need = {"title", "position", "topic", "tags", "difficulty", "source"}
        if set(fm.keys()) != need:
            errors.append("%s/%s frontmatter 字段不齐" % (position, name))
        if fm.get("position") != position:
            errors.append("%s/%s position 不符" % (position, name))
        body = text[text.find("\n---\n", 4) + 5:]
        parts = re.split(r"^## (.+)$", body, flags=re.M)
        for i in range(1, len(parts), 2):
            sec = parts[i].strip()
            if sec in SECTIONS:
                chunks.append({"title": fm.get("title", ""), "section": sec,
                               "file": "knowledge_base/%s/%s" % (position, name),
                               "tags": fm.get("tags", ""), "content": parts[i + 1].strip()})
    return chunks


def bigrams(query):
    s = re.sub(r"\s+", "", query)
    return [s[i:i + 2] for i in range(len(s) - 1)]


# 与 A 的 RagService 一致：不同段落有检索权重，「答题要点」权重最高。
SECTION_WEIGHT = {
    "答题要点": 1.4,
    "常见错误回答": 1.2,
    "核心概念": 1.0,
    "优秀回答范例": 0.9,
    "校招常见提问": 0.6,
}


def retrieve(chunks, query, top_k=3):
    """模拟 A 的 RagService：2 字滑窗命中不同关键词数 → 按片段长度归一化 → 乘段落权重。"""
    grams = set(bigrams(query))
    scored = []
    for c in chunks:
        text = re.sub(r"\s+", "", c["content"])
        text_grams = {text[i:i + 2] for i in range(len(text) - 1)}
        hits = len(grams & text_grams)
        base = hits / (len(text) ** 0.5) if text else 0.0
        score = base * SECTION_WEIGHT.get(c["section"], 1.0)
        scored.append((score, c))
    scored.sort(key=lambda x: x[0], reverse=True)
    return scored[:top_k]


def main():
    qs = load_questions()
    print("题库字段对齐：%d 题，%d 处问题" % (len(qs), len([e for e in errors if "题" in e or "position" in e or "difficulty" in e or "key_points" in e])))

    for pos in ("java-backend", "web-frontend", "qa-test", "data-dev"):
        chunks = load_chunks(pos)
        print("%s 知识库：%d 块" % (pos, len(chunks)))

    cases = [
        ("java-backend", "Redis 缓存穿透怎么办", "redis_cache.md", "答题要点"),
        ("web-frontend", "HTTP 缓存 强缓存 协商缓存", "network_http.md", "答题要点"),
        ("qa-test", "等价类分组取代表值 无效用例只覆盖一个点", "equivalence_boundary.md", "答题要点"),
        ("data-dev", "事实表直接挂维度表 冗余少但关联多", "dimensional_modeling.md", "答题要点"),
    ]
    for pos, query, want_file, want_section in cases:
        hits = retrieve(load_chunks(pos), query)
        top = hits[0][1]
        ok = top["file"].endswith(want_file) and top["section"] == want_section
        print("检索 %r → TOP1: %s [%s] (%.2f)%s" %
              (query, top["file"].split("/")[-1], top["section"], hits[0][0], " ✓" if ok else " ✗"))
        if not ok:
            errors.append("检索 %r 未命中 %s 的「%s」" % (query, want_file, want_section))

    print("=" * 56)
    if errors:
        print("✗ 契约对齐发现 %d 处问题：" % len(errors))
        for e in errors[:20]:
            print("  ", e)
        return 1
    print("✓ B→A 契约对齐通过：题库 9 字段、KB 6 字段、RAG 检索命中均正常")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
