/* interview.js —— 面试页接线：题目弹出 / 作答 / 追问 / 计时 / 录音 / 跳报告 */
(function () {
  "use strict";

  var params = new URLSearchParams(location.search);
  var sid = params.get("sid");
  var posId = params.get("pos") || "";

  var POS_NAMES = {
    "java-backend": "Java 后端开发",
    "web-frontend": "Web 前端开发",
    "qa-test": "测试开发工程师",
    "data-dev": "数据开发工程师"
  };

  var chatArea = document.getElementById("chatArea");
  var input = document.getElementById("answerInput");
  var sendBtn = document.getElementById("sendBtn");
  var endBtn = document.getElementById("endBtn");
  var progressText = document.getElementById("progressText");
  var progressFill = document.getElementById("progressFill");
  var timerEl = document.getElementById("timer");
  var positionName = document.getElementById("positionName");
  var micBtn = document.getElementById("micBtn");

  var currentQ = null;
  var busy = false;
  var recorder = null;
  var audioChunks = [];
  var recording = false;

  /* 计时（TC-008）：刷新页面不能把已用时归零，所以开始时间按 sid 存在本地，
     重新打开同一个会话时接着原来的时间往下算；只有新会话（新 sid）才从 0 开始。 */
  var TIMER_KEY = sid ? "aiInterview:startAt:" + sid : "";
  function loadStartAt() {
    if (TIMER_KEY) {
      try {
        var saved = parseInt(localStorage.getItem(TIMER_KEY), 10);
        if (saved > 0 && saved <= Date.now()) return saved;
        localStorage.setItem(TIMER_KEY, String(Date.now()));
      } catch (e) { /* 隐私模式/禁用存储时退回内存计时，不影响作答 */ }
    }
    return Date.now();
  }
  var startAt = loadStartAt();
  var timerHandle = null;

  function pad(n) { return n < 10 ? "0" + n : "" + n; }

  function refreshTimerText() {
    var s = Math.max(0, Math.floor((Date.now() - startAt) / 1000));
    timerEl.textContent = "已用时 " + pad(Math.floor(s / 60)) + ":" + pad(s % 60);
  }

  function startTimer() {
    refreshTimerText();
    if (timerHandle) clearInterval(timerHandle);
    timerHandle = setInterval(refreshTimerText, 1000);
  }

  function stopTimer() {
    if (timerHandle) { clearInterval(timerHandle); timerHandle = null; }
  }

  function setProgress(index, total) {
    progressText.textContent = "第 " + index + " 题 / 共 " + total + " 题";
    progressFill.style.width = total ? (index / total * 100) + "%" : "0%";
  }

  /* ---------- 打字机：面试官的话一个字一个字冒出来 ---------- */
  /* 为什么要排队：一次作答的回答会连着出两条气泡（先点评、再下一题），
     如果两条同时开始打字，字就交错着往外蹦，看着像乱码。用一条 Promise 链串起来，
     前一条打完才轮到下一条。 */
  var typingChain = Promise.resolve();

  /* 每个字之间的间隔（毫秒）。中文 28ms 左右最像真人在敲，太快没感觉、太慢让人等。 */
  var TYPE_INTERVAL = 28;

  function typewriter(el, text, onDone) {
    // 用 Array.from 切字符：中文一个字一个码点，emoji 这种代理对也不会被切坏
    var chars = Array.from(String(text == null ? "" : text));
    var i = 0;
    el.textContent = "";
    var timer = setInterval(function () {
      i += 1;
      el.textContent = chars.slice(0, i).join("");
      chatArea.scrollTop = chatArea.scrollHeight;
      if (i >= chars.length) {
        clearInterval(timer);
        onDone();
      }
    }, TYPE_INTERVAL);
  }

  /**
   * 往聊天区加一条气泡。
   *
   * @param {string}  role      "me" 学生 / 其他值都当面试官
   * @param {string}  label     气泡上的小标题
   * @param {string}  text      内容
   * @param {boolean} instant   true = 直接整段显示（学生自己的话、报错提示走这条）
   */
  function addBubble(role, label, text, instant) {
    var row = document.createElement("div");
    row.className = "chat-row " + (role === "me" ? "is-student" : "is-interviewer");
    var bubble = document.createElement("div");
    bubble.className = "bubble";
    var lab = document.createElement("span");
    lab.className = "bubble-label";
    lab.textContent = label;
    var p = document.createElement("p");
    p.className = "bubble-text";
    bubble.appendChild(lab);
    bubble.appendChild(p);
    row.appendChild(bubble);
    chatArea.appendChild(row);
    chatArea.scrollTop = chatArea.scrollHeight;

    if (role !== "interviewer" || instant) {
      p.textContent = text == null ? "" : String(text);
    } else {
      typingChain = typingChain.then(function () {
        return new Promise(function (resolve) {
          typewriter(p, text, resolve);
        });
      });
    }
  }

  /* 思考中的计时器。为什么要显示秒数：模型网络抖动时后端会重试，学生只看到三个点在跳，
     完全分不清"在思考"还是"卡死了"。把秒数显示出来，超过 8 秒再补一句"正在重试"，
     等待就从"疑似死机"变成"能理解的过程"。 */
  var thinkingTimer = null;

  function showThinking(on) {
    var old = document.getElementById("thinkingRow");
    if (old) old.parentNode.removeChild(old);
    if (thinkingTimer) { clearInterval(thinkingTimer); thinkingTimer = null; }
    if (!on) return;

    var row = document.createElement("div");
    row.className = "chat-row is-interviewer";
    row.id = "thinkingRow";
    var bubble = document.createElement("div");
    bubble.className = "bubble";
    var dot = document.createElement("span");
    dot.className = "thinking";
    dot.innerHTML = "<span></span><span></span><span></span>";
    var label = document.createElement("span");
    label.className = "thinking-label";
    label.textContent = "面试官思考中…";
    bubble.appendChild(dot);
    bubble.appendChild(label);
    row.appendChild(bubble);
    chatArea.appendChild(row);
    chatArea.scrollTop = chatArea.scrollHeight;

    var startedAt = Date.now();
    thinkingTimer = setInterval(function () {
      var seconds = Math.floor((Date.now() - startedAt) / 1000);
      if (seconds >= 8) {
        label.textContent = "面试官思考中… " + seconds + " 秒，网络有点慢，正在重试";
      } else if (seconds >= 3) {
        label.textContent = "面试官思考中… " + seconds + " 秒";
      }
      chatArea.scrollTop = chatArea.scrollHeight;
    }, 1000);
  }

  function renderQuestion(q) {
    currentQ = q;
    var label = q.is_follow_up ? ("面试官 · 第 " + q.round + " 轮追问") : "面试官";
    addBubble("interviewer", label, q.question);
    setProgress(q.index, q.total);
  }

  /* 会话已经结束时，刷新/重新打开面试页不能再把旧题拿出来让人继续答（TC-008）。
     后端 /question 会返回 finished=true，这里统一拦在渲染之前。 */
  function handleQuestion(q) {
    if (q && q.finished) {
      showSessionFinished();
      return false;
    }
    renderQuestion(q);
    return true;
  }

  function showSessionFinished() {
    currentQ = null;
    busy = true;
    stopTimer();
    if (timerEl) timerEl.textContent = "面试已结束";
    progressText.textContent = "本次面试已结束";
    progressFill.style.width = "100%";
    input.disabled = true;
    sendBtn.disabled = true;
    endBtn.disabled = true;
    if (micBtn) micBtn.disabled = true;
    chatArea.innerHTML = "";

    addBubble("interviewer", "面试官", "本次面试已经结束了，不能再继续作答。可以查看评估报告，或返回首页重新开始。", true);
    var row = document.createElement("div");
    row.className = "chat-row is-interviewer";
    row.innerHTML =
      '<div class="bubble">' +
        '<span class="bubble-label">系统提示</span>' +
        '<div style="margin-top:8px;display:flex;gap:8px;">' +
          '<button class="btn btn-primary" type="button" id="finishedReportBtn">查看评估报告</button>' +
          '<button class="btn btn-ghost" type="button" id="finishedHomeBtn">返回首页</button>' +
        '</div>' +
      '</div>';
    chatArea.appendChild(row);
    chatArea.scrollTop = chatArea.scrollHeight;
    row.querySelector("#finishedReportBtn").addEventListener("click", goReport);
    row.querySelector("#finishedHomeBtn").addEventListener("click", function () { location.href = "index.html"; });
  }

  function goReport() {
    location.href = "report.html?sid=" + encodeURIComponent(sid);
  }

  /* ---------- 结束面试后的「正在生成报告」等待界面 ---------- */
  /* 为什么要在面试页就生成：报告页的 GET /report 如果发现报告还没生成，会现场调模型，
     一调就是十几秒。这期间报告页只能干等（那边也有等待界面兜底），
     而在这里先 POST /finish 生成好，报告页打开就是现成的，体感快很多。 */
  var finishMask = null;
  var finishTimer = null;
  var finishing = false;

  function showFinishMask() {
    if (finishMask) return;
    finishMask = document.createElement("div");
    finishMask.className = "waiting-mask";
    finishMask.innerHTML =
      '<div class="waiting-card">' +
        '<div class="waiting-spinner" aria-hidden="true"></div>' +
        '<h2 class="waiting-title">正在生成你的评估报告</h2>' +
        '<p class="waiting-text">面试官正在逐题复核你的回答，通常需要 10~20 秒，请不要关闭页面。</p>' +
        '<p class="waiting-timer">已等待 0 秒</p>' +
      '</div>';
    document.body.appendChild(finishMask);

    var timerEl = finishMask.querySelector(".waiting-timer");
    var sec = 0;
    finishTimer = setInterval(function () {
      sec += 1;
      if (timerEl) timerEl.textContent = "已等待 " + sec + " 秒";
    }, 1000);
  }

  function finishThenReport() {
    if (finishing) return;
    finishing = true;
    busy = true;
    if (endBtn) endBtn.disabled = true;
    if (sendBtn) sendBtn.disabled = true;
    showFinishMask();

    window.API.finishInterview(sid).then(function () {
      goReport();
    }).catch(function () {
      /* 生成失败也不要卡在面试页：报告页会再试一次（那边有等待界面兜底） */
      goReport();
    });
  }

  function submit() {
    if (busy || !currentQ) return;
    var text = input.value.trim();
    if (!text) { input.focus(); return; }

    /* 不再限制回答字数。
       （早先这里有一道「少于 10 个字就打回去」的前端拦截，现已删除 ——
       学生只答「线程安全」三个字也该正常提交，由面试官自己追问让它展开。） */

    busy = true;
    sendBtn.disabled = true;
    sendBtn.textContent = "发送中…";
    addBubble("me", "我", text);
    input.value = "";

    var qid = currentQ.qid;
    currentQ = null;
    showThinking(true);

    window.API.submitAnswer(sid, qid, text).then(function (r) {
      showThinking(false);
      if (r.next === "finish") {
        if (r.feedback) addBubble("interviewer", "面试官", r.feedback);
        /* 最后一题答完：后端会给一句收尾点评（“好，最后这道题我也记下了…”）。
           先把这句话按打字机显示完、再停一下进入等待页；否则等待遮罩会立刻盖住气泡，
           学生看到的就是“面试官没回应直接跳报告”。 */
        typingChain.then(function () {
          setTimeout(finishThenReport, 1200);
        });
        return;
      }
      if (r.degraded) {
        /* 模型超时或不可用：后端已把作答记下并换了题，但不能一声不吭直接跳过去。
           这里给中文提示 + 「重试 / 刷新继续」两个按钮，不白屏也不丢题。 */
        showDegradedNotice();
        busy = false;
        sendBtn.disabled = true;
        return;
      }
      if (r.feedback) addBubble("interviewer", "面试官", r.feedback);
      if (r.question && !handleQuestion(r.question)) return;
      busy = false;
      sendBtn.disabled = false;
      sendBtn.textContent = "发送";
    }).catch(function (e) {
      showThinking(false);
      busy = false;
      sendBtn.disabled = false;
      sendBtn.textContent = "发送";

      /* INVALID_INPUT 的真实含义是「你提交的题已经不是当前题了」——也就是说，
         上一次提交其实成功了，只是响应慢到学生以为卡住、又按了一次。
         这时候千万不能把旧题塞回去让他重答：旧 qid 永远对不上，会一直 400 死循环，
         只能手动刷新页面才能出来。正确处理是直接拉当前题继续，等于帮他跳过。 */
      if (e && e.code === "INVALID_INPUT") {
        addBubble("面试官", "面试官", "刚才那次回答我收到了，我们继续下一题。", true);
        window.API.getQuestion(sid).then(function (q) {
          if (!handleQuestion(q)) return;
        }).catch(function () {
          addBubble("面试官", "面试官", "题目没拉到，请刷新页面继续。", true);
        });
        return;
      }

      currentQ = { qid: qid, question: "（刚才那题提交失败，请把回答再说一遍）", is_follow_up: false, index: 0, total: 1 };
      var tip = (e && e.code === "TIMEOUT")
        ? "等待超时。可能后端已经收到你的回答了，建议刷新页面看看当前到第几题，不要重复提交。"
        : ("提交失败：" + e.message);
      alert(tip);
    });
  }

  /* ---------- 模型超时/不可用时的提示与重试（TC-024） ---------- */
  /* 为什么不在后端直接报错：契约要求模型异常也要 200 并降级换题；
     但前端如果静默换题，学生不知道刚才的点评为什么没了。这里补一个可见提示，
     点「重试」重新拉当前题，点「刷新继续」整页刷新。 */
  function showDegradedNotice() {
    var row = document.createElement("div");
    row.className = "chat-row is-interviewer";
    row.innerHTML = '<div class="bubble" style="border-color:#E6B450;background:#FFF8E6">' +
      '<span class="bubble-label">系统提示</span>' +
      '<p class="bubble-text">面试官暂时没有响应（模型超时或不可用），本题点评未能生成；你的作答已记录。' +
      '可以点击「重试」获取当前题目，或点击「刷新继续」。</p>' +
      '<div style="margin-top:8px;display:flex;gap:8px;">' +
        '<button class="btn btn-ghost" type="button" id="degradedRetryBtn">重试</button>' +
        '<button class="btn btn-ghost" type="button" id="degradedRefreshBtn">刷新继续</button>' +
      '</div>' +
    '</div>';
    chatArea.appendChild(row);
    chatArea.scrollTop = chatArea.scrollHeight;

    var retryBtn = row.querySelector("#degradedRetryBtn");
    var refreshBtn = row.querySelector("#degradedRefreshBtn");
    retryBtn.addEventListener("click", function () {
      retryBtn.disabled = true;
      refreshBtn.disabled = true;
      retryBtn.textContent = "重试中…";
      window.API.getQuestion(sid).then(function (q) {
        row.parentNode.removeChild(row);
        if (!handleQuestion(q)) return;
        busy = false;
        sendBtn.disabled = false;
        sendBtn.textContent = "发送";
      }).catch(function (e) {
        retryBtn.disabled = false;
        refreshBtn.disabled = false;
        retryBtn.textContent = "重试";
        var tip = row.querySelector(".bubble-text");
        if (tip) {
          tip.textContent = "重试失败：" + (e && e.message ? e.message : "无法连接后端") +
            "。可以再点一次「重试」，或点「刷新继续」。";
        }
      });
    });
    refreshBtn.addEventListener("click", function () { location.reload(); });
  }

  /* ---------- 语音作答（T-C-04）：按住录音，再按结束并转文字 ---------- */
  function stopRecording() {
    if (recorder && recorder.state !== "inactive") recorder.stop();
  }

  function resetMicUI() {
    recording = false;
    if (micBtn) {
      micBtn.classList.remove("is-recording");
      micBtn.title = "点击录音，再点一次结束并转文字";
    }
  }

  function startRecording() {
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      alert("当前浏览器不支持录音，请改用打字作答（用 VSCode Live Server 或 localhost 打开可支持）");
      resetMicUI();
      return;
    }
    navigator.mediaDevices.getUserMedia({ audio: true }).then(function (stream) {
      audioChunks = [];
      recorder = new MediaRecorder(stream);
      recorder.ondataavailable = function (e) {
        if (e.data && e.data.size) audioChunks.push(e.data);
      };
      recorder.onstop = function () {
        stream.getTracks().forEach(function (t) { t.stop(); });
        var blob = new Blob(audioChunks, { type: "audio/webm" });
        if (!blob.size) { alert("没录到声音，请再试一次"); return; }
        input.disabled = true;
        input.placeholder = "正在识别语音…";
        window.API.uploadAudio(blob).then(function (r) {
          var t = (r && r.text) || "";
          input.disabled = false;
          input.placeholder = "输入你的回答…（Ctrl + Enter 发送）";
          if (!t) { alert("没听清，再说一次"); return; }
          input.value = (input.value ? input.value + " " : "") + t;
          input.focus();
        }).catch(function (e) {
          input.disabled = false;
          input.placeholder = "输入你的回答…（Ctrl + Enter 发送）";
          alert("语音识别失败：" + e.message);
        });
      };
      recorder.start();
      recording = true;
      micBtn.classList.add("is-recording");
      micBtn.title = "正在录音，点一下结束";
      setTimeout(function () { if (recording) stopRecording(); }, 200000);
    }).catch(function () {
      resetMicUI();
      alert("拿不到麦克风权限，请检查浏览器授权，或改用打字作答");
    });
  }

  function toggleMic() {
    if (!recording) {
      recording = true;
      micBtn.classList.add("is-recording");
      micBtn.title = "录音中，点一下结束并转文字（最长 200 秒）";
      startRecording();
    } else {
      recording = false;
      micBtn.classList.remove("is-recording");
      micBtn.title = "语音作答";
      stopRecording();
    }
  }

  function init() {
    if (!sid) {
      chatArea.innerHTML = "";
      addBubble("interviewer", "面试官", "会话失效了，请回首页重新选岗位开始。", true);
      sendBtn.disabled = true;
      return;
    }
    positionName.textContent = POS_NAMES[posId] || "模拟面试";
    chatArea.innerHTML = "";
    startTimer();

    if (micBtn) {
      micBtn.removeAttribute("disabled");
      micBtn.title = "点击录音，再点一次结束并转文字";
      micBtn.addEventListener("click", toggleMic);
    }

    window.API.getQuestion(sid).then(function (q) {
      handleQuestion(q);
    }).catch(function (e) {
      addBubble("interviewer", "面试官", "题目加载失败：" + e.message, true);
    });
  }

  sendBtn.addEventListener("click", submit);
  input.addEventListener("keydown", function (e) {
    if (e.ctrlKey && e.key === "Enter") { e.preventDefault(); submit(); }
  });
  endBtn.addEventListener("click", function () {
    if (!confirm("确定结束面试吗？结束后会生成报告。")) return;
    finishThenReport();
  });

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", init);
  } else {
    init();
  }
})();
