/* ============================================================
   api.js —— 全站唯一的网络出口
   ------------------------------------------------------------
   规矩：页面里任何地方都不许直接写 fetch，
        所有请求必须从这里出去。联调时只改下面两个常量。

   字段与 AGENTS.md 第 2 节逐条对应，不许自行改名。

   挂载方式：window.API（不使用 ES Module，理由见 mock.js 顶部说明）
   ============================================================ */

window.API = (function () {
  "use strict";

  /* ============================================================
     ① 后端地址 —— 两种打开方式自动适配，不需要手动改
     ------------------------------------------------------------
     情况 A：从 jar 打开（http://localhost:8080）
             —— 前端和后端同一个地址，留空走相对路径 /api/xxx，
                没有跨域，麦克风也能用（localhost 属于安全上下文）。
     情况 B：用 VSCode Live Server 打开（5500 端口）做联调
             —— 前端和后端不同端口，必须写后端完整地址。
     ============================================================ */
  var API_BASE = (location.port === "8080")
    ? ""
    :location.protocol + "//" + location.hostname + ":8080";

  /* true = 用假数据；false = 打真实后端 */
  var USE_MOCK = false;

  /* 假数据也加一点延迟，好让"思考中"的加载态看得见 */
  var MOCK_DELAY = 600;

  /* ============================================================
     ② 统一错误处理
     ------------------------------------------------------------
     契约：失败时 HTTP 4xx/5xx + { "error": { "code": "...", "message": "..." } }
     拿不到 message 就退回默认中文文案，绝不把堆栈抛给用户。
     ============================================================ */

  function buildError(status, payload) {
    var message = "请求失败（" + status + "），请稍后重试";
    var code = "UNKNOWN";

    if (payload && payload.error) {
      if (payload.error.message) { message = payload.error.message; }
      if (payload.error.code) { code = payload.error.code; }
    }

    var err = new Error(message);
    err.code = code;
    err.status = status;
    return err;
  }

  /* 单个请求的最长等待时间。
     为什么要加：fetch 默认没有超时，后端一旦卡住（模型网络异常重试），
     页面就会无限转圈，学生只能刷新 —— 实测出现过 22 秒的作答请求和随后的死循环。
     40 秒覆盖最慢的「生成报告」与「语音转写」，又不至于真的无限等下去。 */
  var REQUEST_TIMEOUT_MS = 40000;

  /* 基础请求：负责拼地址、校状态码、解析 JSON */
  function request(path, options) {
    var opts = options || {};
    var controller = null;
    var timer = null;
    if (typeof AbortController !== "undefined") {
      controller = new AbortController();
      opts.signal = controller.signal;
      timer = setTimeout(function () { controller.abort(); }, REQUEST_TIMEOUT_MS);
    }

    return fetch(API_BASE + path, opts).then(function (res) {
      if (timer) { clearTimeout(timer); }
      return res.json().catch(function () {
        /* 后端返回了非 JSON（例如网关报错页），给一个兜底对象 */
        return null;
      }).then(function (payload) {
        if (!res.ok) {
          throw buildError(res.status, payload);
        }
        return payload;
      });
    }, function (err) {
      if (timer) { clearTimeout(timer); }
      /* 主动中止：说明等太久了，给一句人话，别让用户对着"加载中"猜 */
      if (err && err.name === "AbortError") {
        var timeoutError = new Error("等待后端超时（超过 " + (REQUEST_TIMEOUT_MS / 1000) + " 秒），请重试或刷新页面");
        timeoutError.code = "TIMEOUT";
        timeoutError.status = 0;
        throw timeoutError;
      }
      /* 连 catch 都没走到，说明网络层就断了（后端没启动 / 端口不对 / 被墙） */
      var netError = new Error("无法连接后端服务，请确认服务已启动");
      netError.code = "NETWORK_ERROR";
      netError.status = 0;
      throw netError;
    });
  }

  /* 假数据延迟包装 */
  function withMock(factory) {
    return new Promise(function (resolve) {
      setTimeout(function () { resolve(factory()); }, MOCK_DELAY);
    });
  }

  /* ============================================================
     ③ 七个业务接口 + 一个语音接口
     ============================================================ */

  /* ① 健康检查：顶部状态条用 */
  function getPing() {
    if (USE_MOCK) {
      return withMock(function () {
        return { msg: "pong", llm_ok: true, version: "0.1.0" };
      });
    }
    return request("/api/ping", { method: "GET" });
  }

  /* ② 岗位列表 */
  function getPositions() {
    if (USE_MOCK) {
      return withMock(function () { return window.Mock.MOCK_POSITIONS; });
    }
    return request("/api/positions", { method: "GET" });
  }

  /* ③ 创建面试会话 */
  function createSession(positionId) {
    if (USE_MOCK) {
      return withMock(function () {
        return {
          session_id: "mock-session-001",
          position_id: positionId,
          total_questions: 8
        };
      });
    }
    return request("/api/session", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ position_id: positionId })
    });
  }

  /* ④ 取当前题（幂等，刷新不跳题） */
  function getQuestion(sessionId) {
    if (USE_MOCK) {
      return withMock(function () { return window.Mock.MOCK_QUESTION; });
    }
    return request("/api/session/" + encodeURIComponent(sessionId) + "/question", {
      method: "GET"
    });
  }

  /* ⑤ 提交答案：返回 feedback / next / follow_up_text / question */
  function submitAnswer(sessionId, qid, answerText) {
    if (USE_MOCK) {
      return withMock(function () { return window.Mock.nextAnswerResult(); });
    }
    return request("/api/session/" + encodeURIComponent(sessionId) + "/answer", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ qid: qid, answer_text: answerText })
    });
  }

  /* ⑥ 结束面试并生成报告（后端可能耗时 5~15 秒） */
  function finishInterview(sessionId) {
    if (USE_MOCK) {
      /* Mock 模式下多等一会儿，模拟真实生成报告的体感 */
      return new Promise(function (resolve) {
        setTimeout(function () { resolve(window.Mock.MOCK_REPORT); }, 1200);
      });
    }
    return request("/api/session/" + encodeURIComponent(sessionId) + "/finish", {
      method: "POST"
    });
  }

  /* ⑦ 取报告（幂等，重复调用不重复扣费） */
  function getReport(sessionId) {
    if (USE_MOCK) {
      return withMock(function () { return window.Mock.MOCK_REPORT; });
    }
    return request("/api/session/" + encodeURIComponent(sessionId) + "/report", {
      method: "GET"
    });
  }

  /* ⑧ 语音转文字：multipart/form-data，字段名必须叫 audio */
  function uploadAudio(blob) {
    if (USE_MOCK) {
      return withMock(function () {
        return { text: "这是语音识别返回的示例文字，你可以直接修改。", duration_ms: 4200 };
      });
    }
    var form = new FormData();
    form.append("audio", blob, "answer.webm");
    return request("/api/asr", { method: "POST", body: form });
  }

  /* ============================================================
     ④ 第二版新增接口：历史记录 / 简历匹配
     ============================================================ */

  /* ⑨ 历史面试记录：GET /api/sessions?limit=20 */
  function getSessions(limit) {
    var n = limit == null ? 20 : limit;
    if (USE_MOCK) {
      return withMock(function () { return window.Mock.MOCK_SESSIONS; });
    }
    return request("/api/sessions?limit=" + encodeURIComponent(n), { method: "GET" });
  }

  /* ⑩ 简历匹配岗位：POST /api/match，入参 {resume_text} */
  function matchResume(resumeText) {
    if (USE_MOCK) {
      return withMock(function () { return window.Mock.matchResumeSmart(resumeText); });
    }
    return request("/api/match", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ resume_text: resumeText })
    });
  }

  /* ============================================================
     ⑤ 对外暴露
     ============================================================ */

  return {
    API_BASE: API_BASE,
    USE_MOCK: USE_MOCK,
    getPing: getPing,
    getPositions: getPositions,
    createSession: createSession,
    getQuestion: getQuestion,
    submitAnswer: submitAnswer,
    finishInterview: finishInterview,
    getReport: getReport,
    uploadAudio: uploadAudio,
    getSessions: getSessions,
    matchResume: matchResume
  };
})();
