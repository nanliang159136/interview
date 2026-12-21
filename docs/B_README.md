# 任务 B · 知识库与内容交付物

软件外包新生实训赛「AI 模拟面试与能力提升系统」中 **任务 B（知识库与内容）** 的完整交付物。
目标：**A 的代码直接读这些文件就能跑，不用改一行代码去适配格式。**

数据结构严格按 `AGENTS.md`（即 `_SHARED_CONTEXT.md`）第 3.1 / 3.2 节，
并与 `接口对齐检查清单.md` 第 1、2 节逐条核对通过。

## 目录结构

```
.
├── AGENTS.md                           共享契约副本（从 _SHARED_CONTEXT.md 复制，供 AI 助手读取）
├── data/
│   └── questions.json                  题库：165 题（四岗位，见下方规模表）
├── knowledge_base/
│   ├── java-backend/                   Java 后端知识库 15 篇
│   ├── web-frontend/                   Web 前端知识库 15 篇
│   ├── qa-test/                        测试开发知识库 15 篇
│   ├── data-dev/                       数据开发知识库 15 篇
│   └── _scoring_notes.md               四维评分细则参考（给人看，程序不读）
├── tools/
│   ├── gen_questions.py                题库生成源（改题改这里，再运行）
│   ├── gen_kb.py                       知识库生成源
│   ├── check_data.py                   题库格式校验
│   ├── check_kb.py                     知识库模板校验
│   ├── check_contract.py               契约对齐 + RAG 检索命中自检
│   ├── gen_excel.py                    从题库生成按岗位拆分的 Excel
│   ├── rewrite_kp.py                   key_points 返工辅助脚本
│   └── test_pick.py                    抽题压力测试
├── docs/
│   ├── SCHEMA.md                       数据结构约定（A 对接前先读）
│   └── 讲解版三题.md                    答辩备用素材
└── 题库_按岗位拆分.xlsx                 按岗位拆分的题库，方便发给 A / 人工审阅
```

## 数据规模

| 岗位 | ID 前缀 | 技术知识 | 项目深挖 | 场景题 | 行为题 | 合计 |
|---|---|---|---|---|---|---|
| Java 后端 `java-backend` | `JB-` | 20 | 10 | 6 | 4 | 40 |
| Web 前端 `web-frontend` | `FE-` | 23 | 10 | 8 | 4 | 45 |
| 测试开发 `qa-test` | `TD-` | 20 | 10 | 6 | 4 | 40 |
| 数据开发 `data-dev` | `DA-` | 20 | 10 | 6 | 4 | 40 |
| 合计 | — | 83 | 40 | 26 | 16 | **165** |
| 知识库篇数 | — | — | — | — | — | 15 × 4 = 60 |

> Web 前端比其它岗位多 5 题，是任务卡要求的「性能优化」方向补题（技术 3 + 场景 2）。
> 四个岗位在题量口径上按任务卡对齐，报告的四维分数可横向比较。

## 内容来源说明

题库与知识库内容由团队（B 岗）借助 AI 辅助起草，再经人工逐题 / 逐篇校对修订后定稿；
考点范围参考牛客高频面经与官方文档，属于团队整理的静态数据，**不是爬虫抓取或搬运**。
知识库 frontmatter 的 `source` 字段统一写：
`团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档`。

## 如何校验（Python 3，仅标准库，无需安装依赖）

```bash
python tools/gen_questions.py  # 如需按生成源重建题库
python tools/gen_kb.py         # 如需按生成源重建知识库
python tools/gen_excel.py      # 如需重建按岗位拆分的 Excel
python tools/check_data.py     # 期望：全部通过，共 165 题
python tools/check_kb.py       # 期望：全部通过，共 60 篇（四岗位各 15）
python tools/test_pick.py      # 期望：压力测试通过
python tools/check_contract.py # 期望：契约对齐通过，RAG 检索命中答题要点
```

## 给 A 的对接要点

1. 题库读 `data/questions.json` 的 `questions` 数组；顶层字段 `version: 1` / `updated_at` / `questions`；
   每题 9 个字段，其中岗位字段是 **`position`**（不是 role）。字段含义见 `docs/SCHEMA.md`。
2. 抽题按 `position` 过滤 + `tags ∩ focus` 命中，`focus` 关键词与 `GET /api/positions` 返回值逐字一致。
   四个岗位的 ID 前缀分别是 `JB-` / `FE-` / `TD-` / `DA-`，题号后三位按题型连续。
3. `key_points` 已按岗位扩充任务卡返工为**完整句子考察点**（6~20 字/条），不再是空格切分的关键词堆，
   判分时按语义理解，不要再用空格/斜杠切词做字面匹配。
4. RAG 扫描 `knowledge_base/{position}/*.md`，按 `##` 切块；frontmatter 6 个字段均为扁平写法，
   不需要 yaml 库；报告 `references[].title` 取 frontmatter 的中文 `title`。
5. 检索验证：用"Redis 缓存穿透怎么办"应命中 `knowledge_base/java-backend/redis_cache.md` 的「答题要点」；
   新岗位可用"等价类划分与边界值"（qa-test）、"星型模型 雪花模型 维度建模"（data-dev）验证。
6. 四维评分键名固定为 `correctness` / `depth` / `logic` / `match`；
   人工参考见 `knowledge_base/_scoring_notes.md`，程序以 `prompts/scoring.md` 为准。

## 契约对齐情况

| 检查项 | 状态 |
|---|---|
| 顶层 `{version, updated_at, questions}` | ✓ |
| 每题 9 字段，含 `position` 而非 `role` | ✓ |
| `position` / `category` 取值受控，`key_points` 为数组 | ✓ |
| 知识库目录 `knowledge_base/{position}/*.md` | ✓ |
| frontmatter `title / position / topic / tags / difficulty / source` | ✓ |
| 二级标题严格 5 个且顺序正确 | ✓ |
| 「答题要点」每篇 8~12 条 | ✓ |
| RAG 检索"缓存穿透"命中「答题要点」 | ✓ |

> 说明：`AGENTS.md` 是本工作区为方便 AI 助手自动读取而保存的共享契约副本；
> 若你已有仓库中的正式版本，以那份为准，本目录内容与之完全一致。
