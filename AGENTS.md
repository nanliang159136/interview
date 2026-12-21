# 接口契约与共用规范 —— 四份任务说明的共同底座

> **使用方法（四人各做一次，5 分钟）**
> 1. 这份文件复制到仓库根目录，改名 **`AGENTS.md`**（Codex / Cursor / Copilot / Claude Code / Codeium 都会自动读取）。
> 2. 找组长要你自己那一份任务说明（`A_后端与AI内核.md` / `B_知识库与内容.md` / `C_前端交互.md` / `D_工程与文档.md`）。
> 3. 在 VSCode 里用 AI 插件打开仓库根目录，把任务说明作为上下文，然后**一次只发一张任务卡**。
> 4. 每张卡做完 → 你验证 → 提交一次 Git → 开 PR。**不要一次性让 AI 把整个模块写完。**

---

## 0. 一句话说清项目

网页版 **AI 模拟面试系统**：选岗位 → AI 提问 → 学生打字或语音作答 → AI 判断是否追问 → 结束后生成四维评分报告。
背后有团队整理的知识库，评分时检索其中要点作依据（RAG）。

- 提交截止 **2026-12-23 12:00**，答辩 **2026-12-23 13:00 起**
- 团队 4 人（A 李湘湘兼任组长），基本零基础，**宁可少做，不要做一半**

---

## 1. 技术栈（已定，任何 AI 不得建议更换）

| 层 | 选型 |
|---|---|
| 前端 | 纯 HTML + CSS + 原生 JS（ES6），**不引入框架、不引入构建工具、不引入图表库**；报告页四维条形图用纯 CSS 绘制 |
| 后端 | **J = JDK 19 + Spring Boot 3.3.5 + Maven**（已定稿；方案 P 作废） |
| 大模型 | 阿里云百炼 `qwen-plus`（OpenAI 兼容模式，与语音识别同一个 Key）/ 备选 DeepSeek、智谱 GLM，均为 OpenAI 兼容接口，换模型只改 baseUrl + model |
| 数据 | 内存结构 + JSON 文件；**不引入 MySQL / Redis / MongoDB** |
| RAG | v1 关键词匹配打分；不引入向量库 |
| 语音 | 浏览器 MediaRecorder 录 webm → `POST /api/asr` → 本地 ffmpeg 转码 → 百炼 `qwen3-asr-flash` 识别 → 文字回填输入框 |

### 明确不做（范围红线，AI 不得扩展）
登录注册权限 · 摄像头/人脸/表情 · 移动端 App · 云部署 · 微服务 · 消息队列 · 前端工程化构建 · 多数据库

---

## 2. 接口契约（**四份任务说明都以此为准，字段名一个都不能改**）

### 2.1 通用约定

- 基础地址：`http://localhost:8080`（方案 J；方案 P 已作废）
- 请求/响应均为 `application/json`，编码 UTF-8
- **成功**：直接返回业务对象（不包 `code/message/data` 外壳）
- **失败**：HTTP 状态码 4xx/5xx + 统一错误体：

```json
{ "error": { "code": "SESSION_NOT_FOUND", "message": "面试会话不存在或已过期" } }
```

| code | HTTP | 含义 |
|---|---|---|
| `SESSION_NOT_FOUND` | 404 | session_id 无效 |
| `QUESTION_NOT_FOUND` | 404 | qid 无效 |
| `INVALID_INPUT` | 400 | 入参缺失/类型错误 |
| `LLM_UNAVAILABLE` | 503 | 大模型调用失败（Key 失效/超时/额度） |
| `ASR_UNAVAILABLE` | 503 | 语音识别未配置或失败 |
| `INTERNAL` | 500 | 其它异常（**不得向前端暴露堆栈**） |

### 2.2 接口清单

**① `GET /api/ping`** —— 健康检查（前端顶部显示服务状态用）

```json
{ "msg": "pong", "llm_ok": true, "version": "0.1.0" }
```
> `llm_ok`：后端能否连上大模型（**做一次 5 秒超时的轻量探测，不发起完整对话；成功缓存 120 秒、失败缓存 5 秒**）。

**② `GET /api/positions`** —— 岗位列表

```json
{ "positions": [
  { "id": "java-backend", "name": "Java 后端开发",
    "description": "面向校招 Java 后端岗位的模拟面试",
    "focus": ["Java 基础","并发与线程池","JVM","Spring","MySQL","Redis","系统设计"] },
  { "id": "web-frontend", "name": "Web 前端开发",
    "description": "面向校招 Web 前端岗位的模拟面试",
    "focus": ["HTML/CSS","JavaScript 核心","浏览器渲染","网络与缓存","框架原理","工程化","性能优化"] },
  { "id": "qa-test", "name": "测试开发工程师",
    "description": "面向校招测试开发岗位的模拟面试",
    "focus": ["测试基础","用例设计","接口测试","自动化与单元测试","数据库与SQL","性能测试","缺陷与流程"] },
  { "id": "data-dev", "name": "数据开发工程师",
    "description": "面向校招数据开发岗位的模拟面试",
    "focus": ["SQL 与优化","数据建模","Python 数据处理","数仓与ETL","数据质量","业务与指标","大数据基础"] }
] }
```

**③ `POST /api/session`** —— 创建面试

请求：`{ "position_id": "java-backend" }`
响应：
```json
{ "session_id": "a1b2c3d4", "position_id": "java-backend", "total_questions": 8 }
```

**④ `GET /api/session/{session_id}/question`** —— 取当前题（幂等，刷新不跳题）

```json
{ "qid": "JB-T-001", "question": "HashMap 与 ConcurrentHashMap 的区别？",
  "type": "技术知识", "round": 1, "is_follow_up": false, "index": 1, "total": 8,
  "finished": false }
```
> `round` = 本题（含追问）作答轮次；`index/total` 用于前端进度条。
> `finished`（2026-12-21 新增，布尔）：会话已结束时为 `true`（报告已生成/答满 8 题/手动结束）。前端拿到 `true` 时不要再渲染旧题，应提示"本次面试已结束"并给查看报告/返回首页入口（`frontend/js/interview.js` 的 `handleQuestion`/`showSessionFinished`）；旧版后端无该字段时按 `false` 处理。

**⑤ `POST /api/session/{session_id}/answer`** —— 提交答案

请求：`{ "qid": "JB-T-001", "answer_text": "学生回答文本" }`
响应：
```json
{
  "feedback": "回答抓住了线程安全的核心，但对扩容机制可以再展开。",
  "next": "follow_up",
  "follow_up_text": "那 ConcurrentHashMap 是怎么保证扩容线程安全的？",
  "question": { "qid": "JB-T-001", "question": "那 ConcurrentHashMap 是怎么保证扩容线程安全的？",
                "type": "技术知识", "round": 2, "is_follow_up": true, "index": 1, "total": 8 },
  "degraded": false
}
```

`next` 取值与前端行为（**这是总分歧义最大的一处，必须严格执行**）：

| next | 含义 | 前端行为 | `question` 字段 |
|---|---|---|---|
| `follow_up` | 追问同一题 | 把 `follow_up_text` 作为面试官新气泡 | **原样返回当前题**（`is_follow_up:true`, `round+1`） |
| `next_question` | 换下一题 | 渲染 `question` 为新气泡 | 下一题 |
| `finish` | 面试结束 | 调用 `POST /finish`，跳报告页 | `null` |

**`degraded`（2026-12-20 新增，布尔，默认 `false`）**：`true` 表示模型超时/不可用或输出无法解析，后端走了兜底（此时 `next` 一般是 `next_question`，`feedback` 为固定过渡句）。
前端收到 `degraded:true` 时**不要静默跳题**，应显示中文提示并提供「重试（重新获取当前题）」/「刷新继续」按钮（`frontend/js/interview.js` 的 `showDegradedNotice`）；不要靠匹配 `feedback` 文案判断。

> **兜底铁律**：无论大模型是否成功、决策层抛出何种异常，该接口**必须返回 200 且 `next` 必为三者之一**。
> 解析失败就降级为 `next_question`，同时把 `degraded` 置为 `true`。

**⑥ `POST /api/asr`** —— 语音转文字

请求：`multipart/form-data`，字段 `audio`（浏览器录的 webm）
响应：`{ "text": "识别出的文字", "duration_ms": 4200 }`
未配置 ASR：HTTP 503 + `{"error":{"code":"ASR_UNAVAILABLE","message":"语音识别服务未配置，请使用文字作答"}}`

**⑦ `POST /api/session/{session_id}/finish`** —— 结束并生成报告（可能耗时 5~15 秒）
**⑧ `GET /api/session/{session_id}/report`** —— 取报告（**幂等**，重复调用不重复扣费）

两者返回**完全相同**的结构：

```json
{
  "session_id": "a1b2c3d4",
  "position_id": "java-backend",
  "position_name": "Java 后端开发",
  "duration_seconds": 620,
  "answered_count": 7,
  "total_count": 8,
  "scores": { "correctness": 3.5, "depth": 3.0, "logic": 4.0, "match": 3.5 },
  "overall": 3.5,
  "highlights": ["你在回答缓存穿透时提到布隆过滤器，思路清晰"],
  "weaknesses": ["对 ThreadLocal 的内存泄漏风险没有展开"],
  "suggestions": ["建议整理一份 JVM 调优的实战案例，用具体参数说明"],
  "references": [{ "title": "Redis 缓存设计", "file": "knowledge_base/java-backend/redis_cache.md" }],
  "qa_history": [
    { "qid": "JB-T-001", "question": "...", "answer": "学生对原题的首轮回答",
      "follow_ups": [{ "question": "追问的问题", "answer": "学生对这次追问的回答" }],
      "abandoned": false }
  ],
  "status": "done"
}
```

**报告结构铁律**：
- `scores` 四个键**固定**为 `correctness`（内容正确性）/ `depth`（知识深度）/ `logic`（逻辑严谨性）/ `match`（岗位匹配度）
- 取值 **1.0 ~ 5.0**，保留一位小数；`overall` = 四项平均（一位小数）
- `status`：`done`（正常）/ `partial`（有题放弃作答）/ `empty`（一题未答）
- 数组字段**永远返回数组**，没有内容时返回 `[]`，**绝不返回 null**
- `answered_count` 与 `total_count` 必须与 `qa_history` 的长度自洽
- `qa_history[].follow_ups` 是**对象数组**，每项 `{ "question": "追问的问题", "answer": "学生对追问的回答" }`；`qa_history[].answer` 只放学生对**原题**的首轮回答，追问的回答放在 `follow_ups` 里、不要拼进 `answer`；追问没回答时 `answer` 为 `""`，没有追问时 `follow_ups` 为 `[]`

**⑨ `GET /api/sessions`** —— 历史报告列表（`?limit=20`，默认 20、上限 100，按创建时间倒序；返回 `{total, sessions:[...]}`）
**⑩ `POST /api/match`** —— 简历匹配：请求 `{"resume_text":"..."}`，返回 `matched / recommended / position_name / reason / confidence / alternatives`

> ⑨⑩ 的完整字段、示例与限制见 `docs/API_CONTRACT_V2.md`；前 8 个接口以本节为准。

---

## 3. 数据文件契约

### 3.1 `data/questions.json`（B 产出，A 只读，C 不关心）

```json
{
  "version": 1,
  "updated_at": "2026-12-15",
  "questions": [
    {
      "id": "JB-T-001",
      "position": "java-backend",
      "category": "技术知识",
      "tags": ["Java 基础", "集合"],
      "difficulty": 2,
      "question": "说说 HashMap 在 JDK8 里的底层结构是怎样的？",
      "key_points": [
        "底层是数组加链表结构",
        "冲突多时转成红黑树",
        "默认初始容量为16",
        "负载因子默认0.75",
        "扩容时容量变为两倍"
      ],
      "follow_ups": ["HashMap 是怎么扩容的？", "HashMap 和 Hashtable 有什么区别？"],
      "good_answer": "HashMap 底层是数组加链表，冲突多时转红黑树；默认容量 16、负载因子 0.75，扩容翻倍……"
    }
  ]
}
```

**约束**：`position` 只能是 `java-backend` / `web-frontend` / `qa-test` / `data-dev` 四值之一；`category` 只能是 `技术知识` / `项目经历深挖` / `场景题` / `行为题`；
`id` 格式为 `JB/FE/TD/DA` + `T/P/S/B` + 三位编号（如 `JB-T-001`），全局唯一、永不复用；
`key_points` **必须是 3~5 条、每条 6~20 字的完整句子数组**（不是关键词堆或分号字符串）。

### 3.2 `knowledge_base/{position}/*.md`（B 产出，A 读取做 RAG）

每篇开头必须有 frontmatter：

```markdown
---
title: Redis 缓存设计
position: java-backend
topic: Redis
tags: [缓存, 穿透, 雪崩]
difficulty: 2
source: 团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档
---

# Redis 缓存设计

## 核心概念
缓存穿透指查询数据库也不存在的数据，缓存不会命中，请求直达数据库；击穿是热点 key 失效瞬间大量请求回源；雪崩是大量 key 同时失效导致数据库压力骤增。三者应对方式不同：穿透用空值缓存或布隆过滤器，击穿用互斥锁或逻辑过期，雪崩用随机过期时间和多级缓存。

## 校招常见提问
- 缓存穿透、击穿、雪崩的区别和应对？
- Redis 常见的过期策略和淘汰策略有哪些？
- 缓存和数据库的数据一致性怎么保证？

## 答题要点
用完整短句罗列（8~12 条，每条不少于 6 字），这段会被 RAG 检索后送给模型判分：
- 缓存穿透：请求不存在的数据，用空值缓存或布隆过滤器
- 缓存击穿：热点 key 过期，用互斥锁或逻辑过期
- 缓存雪崩：大量 key 同时过期，用过期间加随机值或多级缓存
- 缓存穿透和击穿的核心区别是数据是否存在
- 布隆过滤器判断不存在一定准确，判断存在有误判
- 互斥锁只让一个线程回源，其余线程等待或返回旧值
- 逻辑过期不真正过期，后台异步重建缓存
- 多级缓存包括本地缓存和分布式缓存
- 缓存一致性常用先更新数据库再删除缓存
- 热点 key 可以加本地缓存或拆分 key 分散压力

## 优秀回答范例
缓存穿透是查了数据库也没有的数据，所以缓存永远不会命中，请求会一直打到数据库。我会先用空值缓存兜底，再对明显不存在的 key 加布隆过滤器；击穿是热点 key 过期瞬间大量请求回源，用互斥锁只放一个线程重建；雪崩是大量 key 同时过期，给过期时间加随机值并做多级缓存。

## 常见错误回答
- 只说"加缓存"而不说明失效和更新策略
- 把缓存穿透、击穿、雪崩三个概念混为一谈
```

> A 的检索器按 `##` 二级标题切块，**标题名必须严格是「核心概念 / 校招常见提问 / 答题要点 / 优秀回答范例 / 常见错误回答」**，
> 其中「答题要点」是判分依据的核心。

---

## 4. 面试流程状态机（A 实现，C 展示）

```
创建会话
   ↓
[出题] ←──────────────┐
   ↓                   │
[学生作答] ──规则预判──┤
   ↓                   │
[追问判断] 不追问 → [记录得分] → 下一题 ──题数达上限/学生点结束──→ [生成报告]
   │                                       ↑
   追问（同题最多 2 次）→ 回到 [学生作答] ──┘
```

**规则层优先于模型层**（省时省钱，也不怕模型挂掉）：

| 条件 | 决策 |
|---|---|
| 已答满 8 道**不同**的题 | `finish` |
| 整句就是在说「不知道 / 不会 / 没做过 / 跳过」等（去掉这些词与语气词后没有实质内容） | 不追问，下一题，本题标记 `abandoned` |
| 当前题已追问 2 次 | 不追问，下一题（这一轮仍调模型，只让它针对回答写一句点评） |
| 其它情况 | 调大模型判断是否追问；模型说要追问后还要过一道**随机闸门**：本题第 1 次追问 50% 概率放行、第 2 次 25% 概率放行（避免每题都追满 3 轮、节奏太密）。放行 → `follow_up`；未放行 → 不追问、下一题（保留模型对这次回答的点评） |

> 追问硬上限仍是每题 2 次（第 1 次首答 + 最多 2 次追问 = 最多 3 轮）；随机闸门只降低实际追问次数，不放宽上限。

---

## 5. Git 协作规范（四人都要守）

### 5.1 分支
- `main` —— **保持可运行**，所有改动通过 PR 合并；当前仓库未启用 GitHub 分支保护，合并前在 PR 内人工确认 diff 与验证步骤
- 开发不建长期个人分支：每次从最新 `main` 开短生命周期分支（`feat/xxx` / `fix/xxx` / `docs/xxx` / `data/xxx`），PR 合并后即可删除

### 5.2 提交信息
```
feat: 增加会话创建与取题接口
fix: 修复空答案导致评分报错
docs: 补充接口说明
data: 补充前端岗位题库 20 题
chore: 添加 .gitignore
```
**一条提交只做一件事**；每天至少 1 次 push。

### 5.3 每次改完代码的标准动作（四步，缺一不可）
```bash
git checkout main
git pull
git checkout -b fix/xxx          # 按改动类型开短分支（feat/fix/docs/data）
# 只暂存本次改动涉及的文件，别用 git add -A 误带无关修改
git add 改动的文件...
git commit -m "fix: 修复xxx"
git push -u origin fix/xxx
```
然后到 GitHub 网页**开一个 Pull Request**（标题与提交信息一致，描述里写"改了哪些文件、怎么验证"），
**PR 由组长或 D 审核后合并**（当前无强制保护，靠约定不直接往 `main` 推）。

### 5.4 红线
- **绝不 `git push -f`**
- **绝不把 `.env`、API Key、`/sessions/`、`__pycache__/`、`target/`、`node_modules/` 提交上去**
- 冲突解决不了就喊组长，不要硬推

---

## 6. 给 AI 编码助手的硬性约束

1. **只做当前这一张任务卡**，不要顺手改别人的模块，不要改接口字段名
2. **一次最多产出 3~5 个文件**，宁可分批
3. 代码注释用**中文**，变量名用英文；解释"这段在解决什么问题"，因为使用者要能在答辩时逐行讲清
4. 报错必须转成可读中文；**不得把堆栈或 API Key 暴露给前端**
5. API Key **只从环境变量读取**（Spring Boot 不会自动加载 `.env`；`.env.example` 只是变量名说明），任何情况下不得写入源码
6. 模型名单、SDK 版本、API 参数等不确定的信息，**优先按官方文档**；无法确认就留注释 `// 【待核实】` 并在回复里指出
7. **不要编造"已测试通过"**——你没跑过就说没跑过
8. 完成后，回复里**必须包含四件事**：
   - 改了哪些文件，各自干什么
   - **具体的运行/验证步骤**（命令 + 点击路径）
   - 与本文件第 2、3 节契约的**对齐情况**（有没有偏离）
   - 未完成项或风险