# 任务说明 A —— 后端 + AI 内核

> **交给 AI 之前先做三件事**
> 1. 把 `_SHARED_CONTEXT.md` 复制到仓库根目录，改名 **`AGENTS.md`**（AI 会自动读取）。
> 2. 在你的分支上开工：`git checkout -b feat/backend`（首次）或 `git checkout feat/backend`。
> 3. 对话开头固定说这段：
> ```
> 先读 AGENTS.md 和本任务说明。现在只执行【任务卡 T-A-0X】，其余卡先不要动。
> 我是新手，完成后请给出具体的运行验证步骤。
> ```

---

## 1. 你的职责

你是**唯一写后端的人**（组长会和你一起写 `llm` 相关代码）。

| 你负责 | 你不负责 |
|---|---|
| 所有 `/api/*` 接口 | 页面长什么样（C） |
| 大模型调用封装 | 知识库内容写什么（B） |
| 面试流程状态机、追问判断 | README 怎么组织（D） |
| 四维评分 Prompt 与报告 JSON | 部署上线 |
| RAG 检索（读 B 的知识库） | |

**成功标准一句话：C 拿到的是"字段完全符合契约、永不返回 500"的接口。**

---

## 2. 方案选择（由组长拍板，中途不许换）

### 方案 P（Python，默认）
```
Python 3.11 + FastAPI + uvicorn
依赖：fastapi uvicorn openai python-dotenv python-multipart httpx pytest
运行：cd backend && uvicorn main:app --reload --port 8000
自测：http://127.0.0.1:8000/docs
```

### 方案 J（Java）
```
JDK 17 + Spring Boot 3 + Maven + openai-java + springdoc-openapi
运行：IDEA 运行 AiInterviewerApplication
自测：http://localhost:8080/swagger-ui/index.html
前端 html 放 src/main/resources/static/，同端口，无需 CORS
```

---

## 3. 文件规划

### 方案 P
```
backend/
├── main.py            # FastAPI 入口 + 路由 + 全局异常处理 + CORS
├── llm.py             # 大模型调用唯一出口（超时/重试/降级）
├── store.py           # 会话内存存储（dict）+ 持久化到 sessions/*.json
├── interview.py       # 状态机：抽题 / 规则预判 / 追问决策
├── scoring.py         # 评分与报告生成 + 结果校验修正
├── rag.py             # 读 knowledge_base/ 切块 + 关键词检索
├── prompts/
│   ├── interviewer.md
│   ├── follow_up.md
│   └── scoring.md
├── data/questions.json      # B 提供，只读！不要修改
├── sessions/                # 会话数据，已被 .gitignore 忽略
└── tests/test_api.py
```

### 方案 J
```
src/main/java/com/group/aiinterviewer/
├── AiInterviewerApplication.java
├── controller/  PingController, PositionController, SessionController, AsrController
├── service/     LlmService, InterviewService, ScoringService, RagService, SessionStore
├── model/       Question, Session, AnswerRecord, Report, ApiError
├── config/      GlobalExceptionHandler, WebConfig(CORS)
resources/
├── application.properties
├── prompts/{interviewer,follow_up,scoring}.md
├── data/questions.json
└── static/         # C 的产物放这里
```

---

# 任务卡（严格按顺序，一次一张）

## T-A-01 · 打通大模型调用（1~2 小时，最高优先级）

**不通这张，后面全部免谈。**

**要求**
1. 从环境变量读 `LLM_API_KEY`、`LLM_BASE_URL`、`LLM_MODEL`，缺失时抛出带中文说明的错误，提示怎么配。
2. 对外只暴露两个函数：
   - `chat(system: str, user: str, temperature: float = 0.7) -> str`
   - `chat_stream(system: str, user: str) -> Iterator[str]`（P2 再接到前端，先写好备着）
3. 内置 **30 秒超时 + 2 次重试**（退避 1s / 2s）。方案 J 用 `LlmService.chat(...)`，超时用 SDK 的 `timeout`。
4. 异常统一转成 `LlmUnavailableError`，消息分别为：Key 无效 / 额度用尽 / 请求超时 / 网络不可达。
5. 日志只允许出现脱敏 Key：`sk-xxx...abcd`。
6. 文件末尾加自测入口，能直接 `python llm.py` 打印一次回答。

**验证**
```powershell
cd backend
$env:LLM_API_KEY="sk-你的key"
python llm.py
# 期望：终端打印一段"用一句话介绍你自己"的回答
```

**禁止**：硬编码 Key；打印完整 Key；在这里做业务逻辑。

**Git**：做完先别提交，等 T-A-02 一起提交（避免根目录下只有一堆碎文件）。

---

## T-A-02 · 服务骨架 + `/ping` + `/positions`（1 小时）

**要求**
1. FastAPI 应用 + CORS（P1 阶段 `allow_origins=["*"]` 即可）。
2. `GET /api/ping` → `{"msg":"pong","llm_ok":bool,"version":"0.1.0"}`
   - `llm_ok` 必须是个**轻量探测**（例如检查 Key 是否存在 + 一次 1 秒超时的 HEAD/短请求），**不能真发起一次完整对话**。
3. `GET /api/positions` → 严格按契约返回两个岗位（字段、顺序、focus 数组照抄）。
4. 全局异常处理器：
   - 未捕获异常 → 500 + `{"error":{"code":"INTERNAL","message":"服务开小差了，请稍后重试"}}`
   - **绝不把 traceback 返回给前端**
5. 请求日志：`GET /api/positions 200 12ms`
6. 提供 `.env.example`（若 D 还没建）：只有变量名，无值。

**验证**
- `/docs` 里点开两个接口，返回 JSON 与契约**逐字段对照**一致。

**Git**
```bash
git add -A
git commit -m "feat: 搭建 FastAPI 骨架与健康检查、岗位接口"
git push
```
到 GitHub 开 PR：`feat: 后端骨架与基础接口` → 请组长合并。

---

## T-A-03 · 会话存储 + `/session` + 取题（1.5 小时）

**要求**
1. `store.py`：内存 dict 存会话，**每次变更后落盘**到 `sessions/{id}.json`（重启不丢会话，演示更稳）。
   会话结构（后续几张卡都用到，一次定好）：
   ```python
   {
     "id": "a1b2c3d4",
     "position_id": "java-backend",
     "created_at": 1733,
     "asked": ["JB-T-001"],           # 已出过的 qid
     "current_qid": "JB-T-002",
     "follow_up_count": 0,            # 当前题已追问次数（上限 2）
     "answers": [
        {"qid":"JB-T-001","question":"...","answer":"...","feedback":"...",
         "follow_ups":["..."],"abandoned":false}
     ],
     "finished": false,
     "report": null
   }
   ```
2. `POST /api/session` → `{"session_id","position_id","total_questions":8}`
3. `GET /api/session/{id}/question`：
   - `current_qid` 已存在 → **直接返回该题**（幂等，前端刷新不跳题）
   - 否则抽题：优先同岗位、`tags` 与 `focus` 有交集、未出现在 `asked` 中的题；抽完写入 `asked`
   - 返回 `{"qid","question","type","round":1,"is_follow_up":false,"index","total"}`
4. 抽题逻辑写在 `interview.pick_question(session)`，**不要写在路由函数里**。
5. `data/questions.json` 不存在或为空 → **用内置 8 道兜底题** + 打警告，保证 B 没交题库时你也能开发。
6. 错误：不存在的 session_id → 404 `SESSION_NOT_FOUND`。

**验证**
- 连续创建 3 个会话取题：不重复
- 同一会话连取两次：题目不变
- 手删 `data/questions.json` 重启：仍能出题（兜底生效）

---

## T-A-04 · 提交答案 + 追问判断（2 小时，最核心）

**要求**

**(1) 决策层：规则先于模型**（严格按 `AGENTS.md` 第 4 节状态机表）

```python
def decide(session, answer_text, qid) -> dict:
    # 规则 1：放弃作答
    if len(answer_text.strip()) < 10 or any(k in answer_text for k in
            ["不知道","不会","没做过","忘了","跳过"]):
        return {"next": "next_question", "abandoned": True, "skip_model": True}
    # 规则 2：已追问 2 次
    if session["follow_up_count"] >= 2:
        return {"next": "next_question", "abandoned": False, "skip_model": True}
    # 规则 3：答满 8 题
    if len(session["answers"]) >= 8:
        return {"next": "finish", ...}
    # 规则 4：交给模型
    ...
```
规则命中时**不要调用模型**（省时省钱，也避免模型挂掉影响主流程）。

**(2) 模型层**：命中规则 4 时调用 `prompts/follow_up.md`，要求**只输出 JSON**：
```json
{ "should_follow_up": true, "follow_up_text": "那 ConcurrentHashMap 是怎么保证扩容线程安全的？", "feedback": "抓住了线程安全的核心。" }
```
- 解析失败 / 超时 / 抛异常 → **降级为 `next_question`**，`feedback` 用固定文案"收到，我们看下一题。"
- 严禁让异常冒泡出接口。

**(3) 响应组装**（严格按契约 2.2 节 ⑤）
- `next = follow_up` → 返回 `follow_up_text`，`question` 为**当前题原样**且 `is_follow_up:true`、`round+1`，`follow_up_count += 1`
- `next = next_question` → `question` 为 `pick_question` 的结果，`follow_up_count = 0`
- `next = finish` → `question: null`

**(4) 数据落盘**：每次作答写入 `session["answers"]`，追问文本追加到该题的 `follow_ups`。

**`prompts/follow_up.md` 必须包含**：角色设定 + 输入格式 + 输出 JSON 格式 + **一个完整输入输出示例（few-shot）**。
没有示例几乎必然解析失败。temperature 用 0.8（灵活）。

**验证**（在 `/docs` 里手点，四条都要过）
| 输入 | 预期 |
|---|---|
| 答「不知道」 | `next=next_question`，该题 `abandoned:true` |
| 答一段含糊的 30 字回答 | `next=follow_up`，追问与上一答相关 |
| 对追问再答，连续 2 次 | 第 3 次时 `next=next_question` |
| 拔网线后提交 | 返回 200 + 降级结果（**不是 500**） |

**Git**：`feat: 实现作答接口与追问判断`（这张卡单独提交，它是核心，便于回溯）。

---

## T-A-05 · 结束面试 + 四维评分报告（2 小时）

**要求**
1. `POST /api/session/{id}/finish` 生成报告；`GET /api/session/{id}/report` **幂等**返回缓存（不重复扣费）。
2. `prompts/scoring.md`：输入 = 岗位 + 全部问答记录 + RAG 检索到的知识库片段；要求**只输出 JSON**，
   严格按契约 2.2 节 ⑦ 的结构。强制要求：
   - 亮点与不足**必须引用学生原话的片段**（要能在 `qa_history` 里搜到）
   - 建议要**具体可执行**，禁止"多练习""加强学习"这类空话
   - temperature 用 0.3（稳定）
3. **服务端二次校验修正**（这是防模型抽风的最后一道闸）：
   - `scores` 缺键 → 补 3.0；越界 → 截断到 1.0~5.0
   - `overall` 一律由服务端重算（不信模型给的）
   - 数组字段是 null 或非数组 → 转 `[]`
   - `answered_count` 一律由服务端按 `qa_history` 计算
4. **无作答情况**：一题未答 → `status:"empty"`，`scores` 全为 `null` 且 `highlights` 说明"本次未完成作答"；
   有放弃的题 → `status:"partial"`。**任何情况都不能报错**。
5. 耗时可能 5~15 秒，正常返回即可（前端有 loading）。

**验证**
- 完整面一次（≥5 题）→ 四项分数均在 1~5、`overall` 等于平均、`highlights` 里能搜到学生原话
- 一题不答直接 finish → `status:"empty"`，前端不崩
- 同一 session 调 finish 两次 → 第二次更快且内容一致

---

## T-A-06 · RAG 检索（1.5 小时）

**要求**
1. 启动时扫描 `backend/../knowledge_base/{position}/*.md`，解析最简单的 frontmatter（只读 `title/position/tags`，不用引 yaml 库）。
2. 按 **`##` 二级标题**切块，保留 `{title, section, file, content}`。标题名以 B 产出的为准（见 `AGENTS.md` 3.2）。
3. `rag.retrieve(position_id, query, top_k=3)`：
   - **v1 关键词匹配**：中文按 2 字滑窗切词，统计片段命中数 / 长度归一化打分。**不要引入分词库、不要引入向量库。**
4. 评分时把 Top3 拼进 `scoring.md`，并要求模型把用到的片段回填到 `references`（服务端再过滤一遍，只保留真实存在的文件）。
5. 知识库为空 → 返回 `[]`，评分照常（`references: []`），**不能报错**。

**验证**：用"Redis 缓存穿透怎么办"检索，Top1 应为缓存那篇的「答题要点」段。

---

## T-A-07 · 语音识别转发（1 小时，与 C 配合）

**要求**
1. `POST /api/asr` 接收 `multipart/form-data`，字段名 **`audio`**。
2. 转发到云端 ASR（阿里云百炼 Paraformer / 腾讯云 / 讯飞，任选，Key 由组长提供），返回 `{"text": "...", "duration_ms": N}`。
3. 前端最多等 20 秒；超过返回 504 → 契约里的 `ASR_UNAVAILABLE`。
4. **没配 Key 时**：503 + `{"error":{"code":"ASR_UNAVAILABLE","message":"语音识别服务未配置，请使用文字作答"}}`，不要抛 500。
5. 识别结果**只回填输入框，不自动提交**（识别错要能改）。

**验证**：录 5 秒语音 → 返回接近原话的文字。

---

## T-A-08 · 健壮性 + 冒烟测试（1 小时）

- 所有接口：入参缺失/类型错误 → 400 `INVALID_INPUT`
- 日志写 `logs/app.log`（轮转）
- `tests/test_api.py`（pytest + TestClient）覆盖：ping / positions / session / question / answer / report 六个接口，
  **用 monkeypatch 把 `llm.chat` 换掉**，不真实调模型（保证测试快且不花钱）

**验证**：`cd backend && pytest -q` 全绿。

---

## 4. 完成后自检（对着勾）

- [ ] 8 个接口全部返回符合契约的 JSON（逐字段对照 `AGENTS.md` 第 2 节）
- [ ] Key 失效时 `/api/ping` 返回 `llm_ok:false`，其它接口降级而非崩溃
- [ ] 完整面试（出题→追问→结束→报告）耗时 < 40 秒
- [ ] `prompts/` 三个文件齐全，每个都带 few-shot 示例
- [ ] `pytest -q` 全绿
- [ ] 代码里搜不到 `sk-` 开头的明文
- [ ] 每张卡都有对应提交，且都开了 PR

## 5. 你不能让 AI 代劳的

| 事项 | 为什么 |
|---|---|
| 看懂每一行代码 | 答辩会问"这行为什么这么写" |
| 自己在 `/docs` 点一遍每个接口 | AI 说"应该能跑"不算 |
| 每天 2 行踩坑记录写进 `docs/04_开发记录.md` | "自主学习"的得分证据 |
| 保留并解释 `prompts/` | 答辩投屏直接展示 Prompt 工程 |