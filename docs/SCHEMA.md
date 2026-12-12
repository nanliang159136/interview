# 任务 B 数据结构约定（供 A / 全组对接）

> 本文件已按 `_SHARED_CONTEXT.md`（即仓库根目录 `AGENTS.md`）第 3.1 / 3.2 节校准，
> 字段与接口对齐检查清单第 1、2 节逐条核对通过。如契约后续变更，以 `AGENTS.md` 为准。

---

## 1. data/questions.json（题库）

### 1.1 顶层结构

```json
{
  "version": 1,
  "updated_at": "2026-12-12",
  "questions": [ <Question>, <Question>, ... ]
}
```

顶层必须是对象，字段严格为 `version` / `updated_at` / `questions`，不许多也不许少。
`version` 为整数 `1`；`updated_at` 为日期字符串。A 读取 `data["questions"]`。

### 1.2 Question 对象字段（9 个，一个不多、一个不少）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | string | 全局唯一，永不复用 | `JB-T-001` / `JB-P-001` / `JB-S-001` / `JB-B-001`；`FE-*` 同理（前端前缀为 FE） |
| `position` | string | `java-backend` \| `web-frontend` | **岗位标识；A 抽题只依赖 `position` / `tags` / `id`** |
| `category` | string | `技术知识` \| `项目经历深挖` \| `场景题` \| `行为题` | 与 id 中段一一对应 |
| `difficulty` | int | 1 / 2 / 3 | 1=基础概念 2=有一定理解 3=需要项目经验；校招难度多数为 2 |
| `question` | string | 一句话，单一问题 | 每道题只问一件事 |
| `key_points` | string[] | 3~5 条，每条 6~20 字 | **数组**，判分时该看到的关键词/要点 |
| `follow_ups` | string[] | 1~2 条 | 针对学生回答可能触发的深挖，不是随意第二问 |
| `good_answer` | string | 120~250 字，口语化 | 学生能照着说，不要百科词条腔 |
| `tags` | string[] | ≥1 条 | **必须含岗位 focus 关键词**，A 按 `tags ∩ focus` 命中抽题 |

**岗位 focus（tags 用词表，与 `GET /api/positions` 的 focus 数组逐字一致）：**
- Java 后端：`Java 基础`、`并发与线程池`、`JVM`、`Spring`、`MySQL`、`Redis`、`系统设计`
- Web 前端：`HTML/CSS`、`JavaScript 核心`、`浏览器渲染`、`网络与缓存`、`框架原理`、`工程化`

类别与 id 中段对应：
- `T` → 技术知识
- `P` → 项目经历深挖
- `S` → 场景题
- `B` → 行为题

### 1.3 数量分布

| 岗位 | 技术知识 | 项目深挖 | 场景题 | 行为题 | 合计 |
|---|---|---|---|---|---|
| Java 后端 | 20 | 10 | 6 | 4 | 40 |
| Web 前端 | 20 | 10 | 6 | 4 | 40 |
| **合计** | 40 | 20 | 12 | 8 | **80** |

ID 按类别各自三位递增：JB-T-001…JB-T-020，JB-P-001…JB-P-010，JB-S-001…JB-S-006，
JB-B-001…JB-B-004；FE 同理。

---

## 2. knowledge_base/（知识库）

### 2.1 文件组织

```
knowledge_base/
├── java-backend/   15 篇 .md
├── web-frontend/   15 篇 .md
└── _scoring_notes.md   评分细则（给人看，程序不读）
```

### 2.2 单篇模板（AGENTS.md 3.2）

文件开头是 **简单扁平** 的 frontmatter，A 的检索器不用 yaml 库也能解析：

```markdown
---
title: Redis 缓存设计
position: java-backend
topic: Redis 缓存
tags: [Redis, 缓存, 穿透, 雪崩]
difficulty: 2
source: 牛客面经整理 + 官方文档
---
```

- `title`：**中文可读标题**，会显示在报告 `references[].title`（参考来源）。
- `position`：必须与所在目录一致（A 按岗位加载知识库）。
- `tags`：简单数组写法 `[a, b, c]`，A 只读它做关键词匹配。
- `difficulty`：1 / 2 / 3，此处统一为 2（校招难度）。
- `source`：统一写 `牛客面经整理 + 官方文档`，不写具体网址。

正文一级标题 `# <中文标题>`，二级标题**必须严格为以下 5 个且顺序不变**：

```markdown
## 核心概念
## 校招常见提问
## 答题要点
## 优秀回答范例
## 常见错误回答
```

A 的检索器按 `##` 切块，块结构为 `{title, section, file, content}`。各节要求：
- `## 核心概念`：200~400 字，讲清基础概念。
- `## 校招常见提问`：3~6 条问题式列表。
- `## 答题要点`：**全文最重要**——会被切块后送进判分 Prompt。8~12 条短句，
  每条一个独立知识点，句首用 `- ` 列表。
- `## 优秀回答范例`：100~200 字，口语化。
- `## 常见错误回答`：2~4 条典型错误说法。

### 2.3 检索命中约定

A 的 RAG v1 是关键词匹配（中文 2 字滑窗），检索 query 示例："Redis 缓存穿透怎么办"。
因此每篇的 `title` / `topic` / `tags` / 「答题要点」措辞要贴近题库 `tags` 与 `key_points`
用词（如"缓存穿透""最左前缀""重排重绘"）。

---

## 3. 校验脚本

| 脚本 | 作用 |
|---|---|
| `tools/check_data.py` | 校验顶层字段、题库 9 字段、类型、字数、ID 规则、数量分布、focus 命中 |
| `tools/check_kb.py` | 校验 frontmatter 6 字段、5 个标题顺序、答题要点条数、各段字数下限 |
| `tools/test_pick.py` | 模拟 20 个会话抽题，验证同会话不重复、题目分布合理 |

运行环境：Python 3.8+，仅用标准库，无需 pip 安装依赖。
