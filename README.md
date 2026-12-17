# AI 模拟面试与能力提升系统

> 文档状态：初稿（T-D-06 计划 12/19 起定稿）。所有【待补充】【待核实】处必须由组员填真实信息，不要直接删掉标记就提交。

网页版 AI 模拟面试系统：选岗位 → AI 提问 → 学生打字或语音作答 → AI 判断是否追问 → 结束后生成四维评分报告，评分依据来自团队自建知识库（RAG）。

![演示截图](assets/screenshot.png)
【待补充】assets/screenshot.png 尚未提交；定稿前必须补一张真实运行截图。

## 功能特性

- 双岗位题库：Java 后端 40 题 + Web 前端 40 题，共 80 题（`data/questions.json`）
- 本地知识库 30 篇（两岗各 15 篇），评分时检索「答题要点」并在报告里给出参考来源
- 多轮对话 + 智能追问 + 节奏控制（同一题最多追问 2 次，8 题一场）
- 语音 / 文字两种作答：浏览器录音 → 本地 ffmpeg 转码 → 阿里云百炼 `qwen3-asr-flash` 识别；未配置时自动降级为文字
- 四维评分与结构化报告：`correctness` 内容正确性 / `depth` 知识深度 / `logic` 逻辑严谨性 / `match` 岗位匹配度

## 技术栈

| 层 | 选型 | 说明 |
|---|---|---|
| 前端 | HTML + CSS + 原生 JS（ES6） | 不引入框架、不引入构建工具；`frontend/` 为源码 |
| 同源部署 | maven-resources-plugin | 构建时把 `frontend/` 复制到 `target/classes/static/`，启动后直接访问 `http://localhost:8080/` |
| 后端 | Spring Boot 3.3.5 + Maven | `pom.xml` 在根目录，源码在 `src/main/java/` |
| JDK | 19 | 按 `pom.xml` 现状定稿（2026-12-12 拍板）；AGENTS.md 中的 17 作废，以本决策为准 |
| 大模型 | 阿里云百炼 `qwen-plus`（OpenAI 兼容模式） | 与语音识别同一家、填同一个 Key；换服务商只改 `LLM_BASE_URL` 与 `LLM_MODEL` |
| 语音识别 | 阿里云百炼 DashScope `qwen3-asr-flash` | Key 走 `ASR_API_KEY`，**与 `LLM_API_KEY` 填同一个值** |
| 数据 | 内存结构 + JSON / Markdown 文件 | 不引入 MySQL / Redis / MongoDB |
| RAG | v1 关键词匹配打分 | 不引入向量库；按 `##` 标题切块 |
| 接口文档 | Swagger UI | `http://localhost:8080/docs` |

## 目录结构

```
.
├── pom.xml                         后端 Maven 构建（含前端复制插件）
├── src/main/java/                  后端 Java 源码（A）
├── src/main/resources/
│   ├── application.properties      端口、Key、目录等配置
│   ├── data/questions.json         题库内嵌副本（jar 里的兜底 8 题）
│   └── prompts/                    面试官 / 追问 / 评分 Prompt
├── frontend/                       前端源码（C）：首页 / 面试 / 报告三页
├── data/questions.json             正式题库 80 题（B）
├── knowledge_base/                 30 篇知识库（B）：java-backend/ 与 web-frontend/ 各 15 篇
├── tools/                          Python 校验与生成脚本；ffmpeg.exe 不进仓库
├── docs/                           工程过程文档与团队任务说明
├── tests/                          测试用例与测试报告【待建】
├── tasks/                          任务说明存档【待建】
├── assets/                         截图、录屏等答辩素材【待建】
├── AGENTS.md                       接口契约与协作规范（全员必读）
└── .env.example                    环境变量名示例，不含真实 Key
```

## 快速开始

### 1. 环境要求

- JDK：19（2026-12-12 拍板，以 `pom.xml` 为准；AGENTS.md 中的 17 作废）
- Maven 3.x
- Chrome / Edge 浏览器
- 语音作答可选依赖：FFmpeg 3.0+。答辩机器已放 `tools/ffmpeg.exe`；其它机器需自行拷贝一个到该路径，或配 `ASR_FFMPEG_PATH`。**没有 ffmpeg 不影响文字作答主流程。**

### 2. 配置

Spring Boot **不会自动读取 `.env` 文件**；`.env.example` 只是变量名清单。在 PowerShell 里设置（只影响当前窗口）：

```powershell
$env:LLM_API_KEY = "你的百炼 Key（与 ASR 填同一个）"
$env:LLM_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1"
$env:LLM_MODEL = "qwen-plus"
$env:ASR_API_KEY = "同一个百炼 Key"
$env:ASR_MODEL = "qwen3-asr-flash"
$env:ASR_BASE_URL = "https://dashscope.aliyuncs.com"
$env:ASR_ENABLE_ITN = "false"
```

> 后三项已经是默认值，可以省略不填；`LLM_BASE_URL` 与 `LLM_MODEL` 也已是默认值。
> **实际只需要设 `LLM_API_KEY` 和 `ASR_API_KEY` 两个，且填同一个 Key。**

CMD 用 `set 变量名=值`；IntelliJ IDEA 在 Run → Edit Configurations → Environment variables 里填。配置还支持 `ASR_TIMEOUT_MS`、`ASR_FFMPEG_PATH`、`APP_DATA_DIR`、`APP_SESSIONS_DIR`、`APP_KNOWLEDGE_BASE_DIR`。【待补充】把后两个 ASR 变量补进 `.env.example`。

不填 Key 也能启动：`/api/ping` 的 `llm_ok` 为 false，AI 接口降级或返回 503；不填 ASR Key 只是 `/api/asr` 返回 503，文字作答照常。真实 Key 绝不能写入源码或提交。

### 3. 启动后端（含前端，推荐）

```bash
mvn spring-boot:run
```

构建阶段会把 `frontend/` 复制进 `static/`，所以启动后直接打开：

- 首页：`http://localhost:8080/`
- 接口文档：`http://localhost:8080/docs`
- 健康检查：`http://localhost:8080/api/ping`，应看到 `{"msg":"pong","llm_ok":true,"version":"0.1.0"}`

也可以打包后运行：`mvn package` → `java -jar target/ai-interviewer-0.1.0.jar`。

### 4. 用 Live Server 联调（可选）

`frontend/js/api.js` 会自动判断：端口是 8080 走同源相对路径；否则走 `http://10.234.184.141:8080`。

【待核实】这个 IP 是开发机内网地址。换机器用 Live Server 打开时，需把该地址改成运行后端的机器 IP；答辩推荐直接用第 3 步的同源方式，不用改代码。`USE_MOCK` 当前为 `false`，即默认打真实后端。

### 5. 常见问题

| 现象 | 处理 |
|---|---|
| Key 无效 | `/api/ping` 的 `llm_ok` 为 false，作答接口降级；重填 `LLM_API_KEY` 后重启；语音问题查 `ASR_API_KEY`，两个 Key 不通用 |
| 8080 端口占用 | 关闭占用程序后重启；或按 `application.properties` 用环境变量覆盖端口【待核实：变量名】 |
| 语音不可用 | 缺少 `ASR_API_KEY`/ffmpeg 时返回 503 中文提示；单次录音上限 200 秒（Base64 体积限制），静音返回 200 与空字符串，前端提示重说 |
| 数据像被缓存住 | 后端已加 `Cache-Control: no-store`；仍异常时强刷浏览器（Ctrl+F5） |
| 后端未启动 | 页面应显示中文提示而非白屏；若白屏，按接口对齐检查清单第 4 节记录缺陷 |

## 交付物索引

| 材料 | 位置 |
|---|---|
| ① 源代码 | `src/main/java/`、`pom.xml`（后端）；`frontend/`（前端） |
| ② 本地知识库资料 | `knowledge_base/`（30 篇）；题库 `data/questions.json`（80 题） |
| ③ 工程过程文档 | `docs/01_需求分析.md` ~ `docs/07_团队协作记录.md`【待补充】 |
| ④ Git 仓库 | https://github.com/nanliang159136/interview |

【待补充】G3（12/21）验收：找一位没参与项目的同学，只给本 README，看能否 10 分钟内跑起来；跑不起来改 README，不要改代码。
