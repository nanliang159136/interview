# 第二版接口契约（后端已确认）—— 前端照此接线

> **这份是权威版本**：由后端同学 2026-12-13 提供，前端第二版界面和接线严格按此实现。
> 原有 8 个接口（见 `AGENTS.md` 第 2 节）一个都不改，下面只列**本轮新增**。
> 命名风格沿用 `AGENTS.md`：字段用下划线、成功直接返回业务对象、失败返回 `{error:{code,message}}`。
>
> **当前状态**：大模型 Key 已配好，`/api/ping` 返回 `llm_ok:true`，可随时联调。
> 但下列两个新接口后端今天下午才上线，**前端先把页面画好、接 mock 兜底**，接口通了直接用真的，避免来回改。

---

## ① `GET /api/sessions?limit=20` —— 历史面试记录

用途：首页"历史报告"入口，列出做过的面试（按时间倒序，最新在前）。

**请求**：`GET /api/sessions?limit=20`（`limit` 固定传 20）

**成功响应**：

```json
{
  "total": 12,
  "sessions": [
    {
      "session_id": "316bdbdc",
      "position_id": "java-backend",
      "position_name": "Java 后端开发",
      "created_at": "2026-12-13T14:03:51",
      "duration_seconds": 245,
      "status": "done",
      "answered_count": 8,
      "total_count": 8,
      "overall": 3.4
    }
  ]
}
```

**字段说明**：

| 字段 | 类型 | 前端怎么处理 |
|---|---|---|
| `total` | int | 总记录数，可显示在列表标题上（如"共 12 次"） |
| `sessions` | array | 列表本体；**没有记录时是 `[]`，不是 null** |
| `session_id` | string | 点这一条 → 跳 `report.html?sid=该值`；报告页用 `getReport(sid)` 取详情，**不用再请求列表接口** |
| `position_id` / `position_name` | string | 岗位 id 和中文名 |
| `created_at` | ISO 字符串 | `2026-12-13T14:03:51` → **前端自己格式化成 `12-13 14:03`** |
| `duration_seconds` | int | 面试用时秒数，可显示成"4 分 05 秒" |
| `status` | string | `done` / `partial` / `empty` 三态，**样式要区分**（见下） |
| `answered_count` / `total_count` | int | 作答数 / 总题数，显示成"8/8 题" |
| `overall` | number or null | 总分 1.0~5.0；**可能是 null（那场没生成报告），显示 `--`，绝不能显示 NaN** |

**status 三态的显示建议**：

| status | 含义 | 建议样式 |
|---|---|---|
| `done` | 完整做完 | 绿色标签"已完成" |
| `partial` | 有题放弃作答 | 黄色标签"部分完成" |
| `empty` | 没作答 | 灰色标签"未完成" |

**铁律**：
- 按 `created_at` 倒序，最新在第一条（后端已保证）
- 空列表返回 `{ "total": 0, "sessions": [] }`，前端显示空态 **"还没有面试记录"**
- `overall` 为 null 时显示 `--`，不显示 NaN / undefined / 0

---

## ② `POST /api/match` —— 简历匹配岗位

用途：用户粘贴简历/自我介绍 → 推荐最合适的岗位，然后针对性面试。

**请求**：

```json
{ "resume_text": "熟悉 Java、Spring Boot、MySQL，做过高并发接口开发……" }
```

| 字段 | 类型 | 说明 |
|---|---|---|
| `resume_text` | string | 简历正文，**1~2000 字**；为空或超 2000 字后端返回 400 |

**成功响应（匹配到岗位）**：

```json
{
  "matched": true,
  "recommended": "java-backend",
  "position_name": "Java 后端开发",
  "reason": "提到 Spring Boot、MySQL 和接口开发经验，与后端岗位匹配",
  "confidence": 0.8,
  "alternatives": [
    { "position_id": "web-frontend", "position_name": "Web 前端开发", "reason": "..." }
  ]
}
```

**成功响应（这份简历跟所有技术岗位都没关系）**：

```json
{
  "matched": false,
  "recommended": "",
  "position_name": "暂不合适",
  "reason": "简历是幼儿园教师和仓库管理经历，无任何技术栈或开发项目描述",
  "confidence": 0.15,
  "alternatives": []
}
```

> 为什么会有第二种：早先提示词强制模型必须从给定的岗位列表里选一个，结果一份幼师简历被推荐成
> 「Web 前端开发 80%」，理由还是「简历里没有 Java/MySQL 关键词」。这种硬凑比说"不合适"更伤信任，
> 所以加了 `matched` 字段。**前端必须按它来决定要不要显示「用这个岗位面试」按钮** ——
> `recommended` 为空时拿它去 `createSession` 会返回 400。

| 字段 | 类型 | 前端怎么处理 |
|---|---|---|
| `matched` | boolean | **新增**。`false` = 这份简历不适合这些技术岗位；此时不要显示「用这个岗位面试」按钮 |
| `recommended` | string | **推荐岗位 id（注意不是 position_id）**；只会是 `java-backend` / `web-frontend` / `qa-test` / `data-dev` 之一，`matched=false` 时是空字符串 |
| `position_name` | string | 岗位中文名，显示在结果卡片上；`matched=false` 时是「暂不合适」 |
| `reason` | string | 一句话推荐理由，直接显示（`matched=false` 时说明这份简历是什么背景、建议怎么做） |
| `confidence` | number | 0~1 的小数，画成进度条（如 0.8 → 80%）；`matched=false` 时不超过 0.2 |
| `alternatives` | array | 备选岗位数组，每项含 `position_id` / `position_name` / `reason`；`matched=false` 时是空数组 |

**失败**：`resume_text` 为空或 >2000 字 → HTTP 400，`message` 是中文，**直接用现成的错误处理显示**（`{error:{code,message}}`）。

**铁律**：
- `recommended` 只会是已有岗位 id（`java-backend` / `web-frontend` / `qa-test` / `data-dev`），不会返回题库里没有的岗位
- 拿到 `recommended` 后**直接调 `createSession(recommended)`**，和首页选岗走同一条路（即跳 `interview.html?sid=...&pos=...`）
- 模型不可用时后端会**自动降级成关键词判断**（按四个岗位的特征词命中数取最高；全不命中返回 `matched=false`），照样返回 200，前端不用报错

---

## ③ `POST /api/feedback` —— 提建议（后端本轮未提供，前端先做本地版）

> ⚠️ 后端这次的消息里**没有**这个接口。按之前定的：前端先用 localStorage 做本地版（答辩能演示），后端哪天做了再切过来。此节仅作预留记录。

```json
{ "content": "希望报告页能导出成图片", "contact": "选填" }
```

返回：`{ "feedback_id": "F-001", "message": "感谢你的建议" }`

存 `data/feedback.json`，不调 AI。前端提交后弹"感谢反馈"即可。

---

## 通用错误码（沿用 AGENTS.md，不新增）

| code | HTTP | 含义 |
|---|---|---|
| `INVALID_INPUT` | 400 | 入参缺失/超长/类型错误（如简历为空或 >2000 字） |
| `LLM_UNAVAILABLE` | 503 | 大模型调用失败（本接口会自动降级，一般不会出现） |
| `INTERNAL` | 500 | 其它异常（不暴露堆栈） |

错误统一格式：`{ "error": { "code": "...", "message": "中文说明" } }`，前端 `api.js` 里 `buildError` 已处理，不用改。

---

## 前端接线要点（照这个写，别自己发挥）

**api.js 要新增 2 个函数**（挂到 `window.API`）：

1. `getSessions(limit)` → `GET /api/sessions?limit=20`
   - mock 兜底：返回 `window.Mock.MOCK_SESSIONS`（含 done/partial/empty/null 各种样例）
2. `matchResume(resumeText)` → `POST /api/match`，body `{resume_text}`
   - mock 兜底：返回 `window.Mock.MOCK_MATCH`

**mock.js 要新增 2 份假数据**：
- `MOCK_SESSIONS`：`{total, sessions:[...]}`，至少覆盖 done/partial/empty 三态 + 一个 `overall:null`
- `MOCK_MATCH`：`{matched, recommended, position_name, reason, confidence, alternatives}`（`matched` 是后加的，别忘了给个 `true`）

**三个功能页接线**：
- 历史记录页：调 `getSessions(20)` → 列表；`created_at` 格式化成 `MM-DD HH:mm`；`overall==null` 显示 `--`；点条目跳 `report.html?sid=...`
- 简历匹配页：调 `matchResume(text)` → 结果卡（推荐岗位 + reason + confidence 进度条 + alternatives）；点"用这个岗位面试"→ `createSession(recommended)` → 跳面试页。**`matched === false` 时不要显示这个按钮**，`recommended` 为空会 400
- 提建议：先用本地版（localStorage），不调接口

**联调顺序**：接口下午上线后，把 api.js 里新接口路径确认一遍，直接用真数据跑；旧接口不用动。

---

## 补充：作答接口新增 `degraded` 字段（2026-12-20）

> 原有 8 个接口仍不变；只是 `POST /api/session/{session_id}/answer` 的响应**新增一个布尔字段**，旧字段与取值语义不动。

```json
{
  "feedback": "收到，我们看下一题。",
  "next": "next_question",
  "follow_up_text": null,
  "question": { "...": "下一题" },
  "degraded": true
}
```

| 字段 | 类型 | 前端怎么处理 |
|---|---|---|
| `degraded` | boolean | `true` = 模型超时/不可用或输出无法解析，后端走了兜底（`next` 通常是 `next_question`）；前端应显示中文提示，并提供「重试（重新获取当前题）」/「刷新继续」按钮，不要静默跳题。`false` 或旧版响应无该字段时按正常流程处理 |

- 不要再通过匹配 `feedback` 文案判断是否降级；
- 详细字段说明与兜底铁律见 `AGENTS.md` 第 2 节 ⑤。

---

## 补充：题目视图新增 `finished` 字段（2026-12-21）

> `GET /api/session/{session_id}/question` 的响应新增一个布尔字段 `finished`，已有 7 个字段不变。

```json
{ "qid": "JB-T-001", "question": "HashMap 与 ConcurrentHashMap 的区别？",
  "type": "技术知识", "round": 1, "is_follow_up": false, "index": 1, "total": 8,
  "finished": false }
```

| 字段 | 类型 | 说明 |
|---|---|---|
| `finished` | boolean | `true` = 该会话已结束（报告已生成/答满 8 题/手动结束），当前题不再可作答。前端收到 `true` 时不再渲染旧题，应提示"本次面试已结束"并给「查看评估报告」/「返回首页」入口（见 `frontend/js/interview.js` `handleQuestion`/`showSessionFinished`）；旧版后端无该字段时按 `false` 处理。 |

- 配合 `frontend/interview.js` 的计时持久化：开始时间按 `sid` 存在 `localStorage`（键 `aiInterview:startAt:<sid>`），刷新同一会话计时不归零。
