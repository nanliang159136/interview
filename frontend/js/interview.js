/* interview.js —— 面试页接线：题目弹出 / 作答 / 追问 / 计时 / 录音 / 跳报告 */
(function () {
  "use strict";

  var params = new URLSearchParams(location.search);
  var sid = params.get("sid");
  var posId = params.get("pos") || "";

  var POS_NAMES = {
    "java-backend": "Java 后端开发",
    "web-frontend": "Web 前端开发"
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
  var startAt = Date.now();
  var recorder = null;
  var audioChunks = [];
  var recording = false;

  function pad(n) { return n < 10 ? "0" + n : "" + n; }

  function startTimer() {
    setInterval(function () {
      var s = Math.floor((Date.now() - startAt) / 1000);
      timerEl.textContent = "已用时 " + pad(Math.floor(s / 60)) + ":" + pad(s % 60);
    }, 1000);
  }

  function setProgress(index, total) {
    progressText.textContent = "第 " + index + " 题 / 共 " + total + " 题";
    progressFill.style.width = total ? (index / total * 100) + "%" : "0%";
  }

  function addBubble(role, label, text) {
    var row = document.createElement("div");
    row.className = "chat-row " + (role === "me" ? "is-student" : "is-interviewer");
    var bubble = document.createElement("div");
    bubble.className = "bubble";
    var lab = document.createElement("span");
    lab.className = "bubble-label";
    lab.textContent = label;
    var p = document.createElement("p");
    p.className = "bubble-text";
    p.textContent = text == null ? "" : String(text);
    bubble.appendChild(lab);
    bubble.appendChild(p);
    row.appendChild(bubble);
    chatArea.appendChild(row);
    chatArea.scrollTop = chatArea.scrollHeight;
  }

  function showThinking(on) {
    var old = document.getElementById("thinkingRow");
    if (old) old.parentNode.removeChild(old);
    if (!on) return;
    var row = document.createElement("div");
    row.className = "chat-row is-interviewer";
    row.id = "thinkingRow";
    var bubble = document.createElement("div");
    bubble.className = "bubble";
    var dot = document.createElement("span");
    dot.className = "thinking";
    dot.innerHTML = "<span></span><span></span><span></span>";
    bubble.appendChild(dot);
    row.appendChild(bubble);
    chatArea.appendChild(row);
    chatArea.scrollTop = chatArea.scrollHeight;
  }

  function renderQuestion(q) {
    currentQ = q;
    var label = q.is_follow_up ? ("面试官 · 第 " + q.round + " 轮追问") : "面试官";
    addBubble("interviewer", label, q.question);
    setProgress(q.index, q.total);
  }

  function goReport() {
    location.href = "report.html?sid=" + encodeURIComponent(sid);
  }

  function submit() {
    if (busy || !currentQ) return;
    var text = input.value.trim();
    if (!text) { input.focus(); return; }

    /* 太短的回答直接拦在本地：发出去后端也不会追问，只会静默换题，
       用户会以为「我还没说完就被跳过了」。这里给明确反馈，比默默换题友好得多。 */
    if (text.length < 10) {
      alert("再多说两句吧 —— 回答少于 10 个字，面试官没法判断你的水平。");
      input.focus();
      return;
    }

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
      if (r.feedback) addBubble("interviewer", "面试官", r.feedback);
      if (r.next === "finish") { goReport(); return; }
      if (r.question) renderQuestion(r.question);
      busy = false;
      sendBtn.disabled = false;
      sendBtn.textContent = "发送";
    }).catch(function (e) {
      showThinking(false);
      busy = false;
      sendBtn.disabled = false;
      sendBtn.textContent = "发送";
      currentQ = { qid: qid, question: "（刚才那题提交失败，请把回答再说一遍）", is_follow_up: false, index: 0, total: 1 };
      alert("提交失败：" + e.message);
    });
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
      addBubble("interviewer", "面试官", "会话失效了，请回首页重新选岗位开始。");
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
      renderQuestion(q);
    }).catch(function (e) {
      addBubble("interviewer", "面试官", "题目加载失败：" + e.message);
    });
  }

  sendBtn.addEventListener("click", submit);
  input.addEventListener("keydown", function (e) {
    if (e.ctrlKey && e.key === "Enter") { e.preventDefault(); submit(); }
  });
  endBtn.addEventListener("click", function () {
    if (!confirm("确定结束面试吗？结束后会生成报告。")) return;
    window.API.finishInterview(sid).then(goReport).catch(goReport);
  });

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", init);
  } else {
    init();
  }
})();
