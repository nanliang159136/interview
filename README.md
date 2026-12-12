# interview

## 语音作答的转码依赖（T-A-07）

`POST /api/asr` 要把浏览器录的 webm 转成 16kHz 单声道 WAV 再送云端识别，这一步依赖本机有 `ffmpeg`。

- **仓库不携带二进制**（`tools/` 已加进 `.gitignore`，ffmpeg 单个就有 40MB+）。
- 默认查找顺序：`app.asr.ffmpeg-path` 配置 → `./tools/ffmpeg.exe` → `../tools/ffmpeg.exe` → 系统 `PATH` 里的 `ffmpeg`。
- 需要版本 **FFmpeg 3.0+**（要能解 opus）。任意完整版 ffmpeg.exe 拷到 `tools/ffmpeg.exe` 即可，不用改代码。
- **答辩机器上已经就位**：`tools/ffmpeg.exe`（3.0.1，实测能把 webm/opus 转成 16kHz 单声道 WAV）。
- 找不到 ffmpeg 不会导致启动失败，只是 `/api/asr` 返回 503「语音转码工具不可用，请使用文字作答」，文字作答主流程完全不受影响。

## 语音识别厂商（T-A-07 第二段）

转好码之后由**阿里云百炼（DashScope，华北2·北京）**的 `qwen3-asr-flash` 模型识别。

- Key 只从环境变量 `ASR_API_KEY` 读（形如 `sk-ws-…`，在百炼控制台 API-KEY 页获取），**源码和配置文件里没有任何真实 Key**。
- 相关配置：`asr.model` / `asr.base-url` / `asr.enable-itn`（分别对应 `ASR_MODEL` / `ASR_BASE_URL` / `ASR_ENABLE_ITN`）。
- **单次录音上限 200 秒（约 3 分 20 秒），不是厂商文档写的 5 分钟**。原因：厂商限制是「Base64 后 ≤ 10MB」，而 Base64 会让字节膨胀成 4/3，10MB ÷ 4 × 3 = 7.5MB 原始 → 7.5MB ÷ 32000 字节/秒 ≈ 234 秒，这才是真正的天花板；取 200 秒是为了留 1.5MB 余量（200 秒 → 6.4MB 原始 → 约 8.5MB Base64）。超过就返回 400 并提示分段作答。
- 没有语音（静音/噪音）时**返回 200 与空字符串**，不是错误 —— 前端据此提示「没听清，再说一次」。
- 失败一律 503 `ASR_UNAVAILABLE`，提示语区分「鉴权失败（查 `ASR_API_KEY`）」/「调用过于频繁」/「暂时不可用」三种，任何情况都不会返回 500。
- 注意：这个 Key 与 `LLM_API_KEY`（DeepSeek，用于出题/追问/评分）**不是同一家、不通用**。
