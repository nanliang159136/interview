# -*- coding: utf-8 -*-
"""知识库格式校验：frontmatter、5 个标题顺序、答题要点条数、各段字数下限。仅用标准库。"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
KB = os.path.join(ROOT, "knowledge_base")
SECTIONS = ["## 核心概念", "## 校招常见提问", "## 答题要点", "## 优秀回答范例", "## 常见错误回答"]
MIN_LEN = {"核心概念": 100, "校招常见提问": 40, "答题要点": 120, "优秀回答范例": 80, "常见错误回答": 30}

# 四个岗位的目录名（与 PositionService 的 focus、题库 ID 前缀一致）
ROLES = ("java-backend", "web-frontend", "qa-test", "data-dev")
# 已交付岗位：目录必须存在且每岗 ≥15 篇，缺一篇就报错
DELIVERED_ROLES = ("java-backend", "web-frontend")
TARGET_PER_ROLE = 15
TARGET_TOTAL = len(ROLES) * TARGET_PER_ROLE  # 60
BASE_TOTAL = len(DELIVERED_ROLES) * TARGET_PER_ROLE  # 30

errors = []
warns = []
files = []
counts = {role: 0 for role in ROLES}


for role in ROLES:
    d = os.path.join(KB, role)
    if not os.path.isdir(d):
        if role in DELIVERED_ROLES:
            errors.append("缺少目录 knowledge_base/%s" % role)
        else:
            warns.append("knowledge_base/%s 尚未交付（目录不存在），暂不检查配额" % role)
        continue
    for name in sorted(os.listdir(d)):
        if name.endswith(".md"):
            files.append((role, name, os.path.join(d, name)))
            counts[role] += 1


def check(role, name, path):
    with open(path, encoding="utf-8") as f:
        text = f.read()
    tag = "knowledge_base/%s/%s" % (role, name)

    # frontmatter
    m = re.match(r"\A---\n(.*?)\n---\n", text, re.S)
    if not m:
        errors.append("%s frontmatter 缺失或格式错误" % tag)
        return
    fm = m.group(1)
    # AGENTS.md 3.2 要求 6 个字段，且都是简单 key: value，不能有嵌套
    fields = {}
    for line in fm.splitlines():
        if ":" in line:
            k, v = line.split(":", 1)
            fields[k.strip()] = v.strip()
    need = {"title", "position", "topic", "tags", "difficulty", "source"}
    missing = need - set(fields)
    if missing:
        errors.append("%s frontmatter 缺少字段: %s" % (tag, sorted(missing)))
    extra = set(fields) - need
    if extra:
        errors.append("%s frontmatter 多余字段: %s" % (tag, sorted(extra)))
    if fields.get("position") != role:
        errors.append("%s position 与所在目录不一致: %r" % (tag, fields.get("position")))
    title = fields.get("title", "")
    if not title or re.match(r"^[a-zA-Z0-9_\-]+$", title):
        errors.append("%s title 应为中文可读标题" % tag)
    if "牛客面经整理" not in fields.get("source", ""):
        errors.append("%s source 标注不规范" % tag)
    if not re.fullmatch(r"\[[^\]]+\]", fields.get("tags", "")):
        errors.append("%s tags 应为简单数组写法 [a, b, c]" % tag)
    if fields.get("difficulty") not in ("1", "2", "3"):
        errors.append("%s difficulty 应为 1/2/3" % tag)

    # 标题顺序
    heads = re.findall(r"^## .+$", text, re.M)
    if heads != SECTIONS:
        errors.append("%s 二级标题顺序错误或有缺: %s" % (tag, heads))

    # 分段内容
    parts = {}
    for i, sec in enumerate(SECTIONS):
        start = text.find(sec) + len(sec)
        end = text.find(SECTIONS[i + 1]) if i + 1 < len(SECTIONS) else len(text)
        parts[sec[3:]] = text[start:end].strip()

    for sec, body in parts.items():
        if len(body) < MIN_LEN[sec]:
            errors.append("%s [%s] 字数过少: %d < %d" % (tag, sec, len(body), MIN_LEN[sec]))

    points = [l for l in parts["答题要点"].splitlines() if l.strip().startswith("- ")]
    if not (8 <= len(points) <= 12):
        errors.append("%s 答题要点应为 8~12 条，实际 %d" % (tag, len(points)))
    for p in points:
        if len(p.strip()) < 6:
            errors.append("%s 答题要点过短: %s" % (tag, p.strip()))

    qs = [l for l in parts["校招常见提问"].splitlines() if l.strip().startswith("- ")]
    if len(qs) < 3:
        errors.append("%s 校招常见提问少于 3 条" % tag)

    bads = [l for l in parts["常见错误回答"].splitlines() if l.strip().startswith("- ")]
    if len(bads) < 2:
        errors.append("%s 常见错误回答少于 2 条" % tag)


for role, name, path in files:
    check(role, name, path)

# 总数：先守两岗底线 30，再提醒四岗目标 60；达到目标前只提示不判错，避免扩充期间每次都红
if len(files) < BASE_TOTAL:
    errors.append("知识库总篇数 %d < %d（现有两岗的底线）" % (len(files), BASE_TOTAL))
elif len(files) < TARGET_TOTAL:
    warns.append("知识库总篇数 %d，目标 %d（四岗各 %d 篇），差额 %d 篇"
                 % (len(files), TARGET_TOTAL, TARGET_PER_ROLE, TARGET_TOTAL - len(files)))

for role in ROLES:
    n = counts[role]
    if n >= TARGET_PER_ROLE:
        continue
    if role in DELIVERED_ROLES:
        errors.append("%s 篇数 %d < %d" % (role, n, TARGET_PER_ROLE))
    elif n == 0:
        # 目录不存在时上面已经加过提醒；目录存在但为空也提醒一句
        if os.path.isdir(os.path.join(KB, role)):
            warns.append("knowledge_base/%s 尚未交付（0 篇），暂不检查配额" % role)
    else:
        errors.append("%s 篇数 %d < %d" % (role, n, TARGET_PER_ROLE))

print("=" * 56)
print("知识库校验结果")
print("=" * 56)
if errors:
    print("发现 %d 处格式错误：" % len(errors))
    for e in errors[:60]:
        print("  ✗", e)
    if len(errors) > 60:
        print("  ... 另有 %d 处" % (len(errors) - 60))
    sys.exit(1)

detail = " / ".join("%s %d" % (role, counts[role]) for role in ROLES if counts[role] > 0)
print("✓ 全部通过：共 %d 篇（%s），格式错误 0 处" % (len(files), detail))
for w in warns:
    print("  · 提醒：%s" % w)
