/* report.js —— 报告页接线：真实数据 / 三态 / 四维评分 / 问答回顾 / 来源 */
(function () {
  "use strict";

  var params = new URLSearchParams(location.search);
  var sid = params.get("sid");

  var DIMS = [
    { key: "correctness", label: "内容正确性", comment: "主要概念基本准确，个别细节有偏差。" },
    { key: "depth", label: "知识深度", comment: "停在结论层面，缺少机制和取舍的展开。" },
    { key: "logic", label: "逻辑严谨性", comment: "表达有条理，因果关系讲得清楚。" },
    { key: "match", label: "岗位匹配度", comment: "回答与岗位考察点的贴合程度。" }
  ];

  function esc(s) {
    return String(s == null ? "" : s)
      .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  function fmtDuration(sec) {
    sec = Number(sec) || 0;
    var m = Math.floor(sec / 60), s = sec % 60;
    return m + " 分 " + s + " 秒";
  }

  function scoreNote(status) {
    if (status === "empty") return "本场没有作答记录，下次试试写下你的思路。";
    if (status === "partial") return "部分题目未完成，补全会更准确。";
    return "基础扎实，深度还有提升空间";
  }

  function renderSummary(d) {
    var info = document.querySelector(".report-summary .info");
    var h1 = info.querySelector("h1");
    var meta = info.querySelector(".meta-line");
    h1.textContent = d.position_name || "模拟面试";
    meta.textContent = "用时 " + fmtDuration(d.duration_seconds) +
      " · 作答 " + (d.answered_count || 0) + " / " + (d.total_count || 0) + " 题";

    var num = document.querySelector(".score-num");
    num.innerHTML = esc(d.overall == null ? "-" : d.overall) + "<small>/ 5.0</small>";
    document.querySelector(".score-note").textContent = scoreNote(d.status);
  }

  function renderDims(d) {
    var box = document.querySelector(".dim-list");
    box.innerHTML = "";
    var scores = d.scores || {};
    DIMS.forEach(function (dim) {
      var val = Number(scores[dim.key]) || 0;
      var item = document.createElement("div");
      item.className = "dim-item";
      item.innerHTML =
        '<div class="dim-head"><span>' + dim.label + '</span><span class="dim-val">' + val.toFixed(1) + '</span></div>' +
        '<div class="dim-track"><div class="dim-fill" style="width:' + (val / 5 * 100) + '%"></div></div>' +
        '<p class="dim-comment">' + dim.comment + '</p>';
      box.appendChild(item);
    });
  }

  function fillList(ul, list, emptyText) {
    if (!ul) return;
    var arr = Array.isArray(list) ? list : [];
    if (!arr.length) arr = [emptyText];
    ul.innerHTML = arr.map(function (x) { return "<li>" + esc(x) + "</li>"; }).join("");
  }

  function findPanelByTitle(re) {
    var panels = document.querySelectorAll(".panel");
    for (var i = 0; i < panels.length; i++) {
      var h = panels[i].querySelector("h2");
      if (h && re.test(h.textContent)) return panels[i];
    }
    return null;
  }

  function renderHighlights(d) {
    var cards = document.querySelectorAll(".card-list .info-card");
    if (!cards.length) return;
    fillList(cards[0].querySelector("ul"), d.highlights, "本场暂无亮点记录。");
    fillList(cards[1].querySelector("ul"), d.weaknesses, "本场暂无不足记录。");
    fillList(cards[2].querySelector("ul"), d.suggestions, "继续练习，加油。");
  }

  function renderReferences(d) {
    var panel = findPanelByTitle(/参考来源/);
    if (!panel) return;
    var refs = Array.isArray(d.references) ? d.references : [];
    if (!refs.length) { panel.style.display = "none"; return; }
    panel.style.display = "";
    var ul = panel.querySelector("ul.ref-list") || panel.querySelector("ul");
    if (!ul) return;
    ul.innerHTML = refs.map(function (r) {
      var name = typeof r === "string" ? r : (r.title || r.name || "");
      var file = (r && typeof r === "object") ? (r.file || r.path || "") : "";
      return "<li>" + esc(name) + (file ? " <span class=\"ref-file\">" + esc(file) + "</span>" : "") + "</li>";
    }).join("");
  }

  function renderQa(d) {
    var panel = findPanelByTitle(/回顾|问答|面试记录/);
    if (!panel) return;
    var qa = Array.isArray(d.qa_history) ? d.qa_history : [];
    var body = panel.querySelector(".qa-body") ? panel : panel;
    var keptTitle = panel.querySelector("h2") ? panel.querySelector("h2").outerHTML : "<h2>面试回顾</h2>";
    var html = keptTitle;
    if (!qa.length) {
      html += "<p>本场没有作答记录。</p>";
    } else {
      html += qa.map(function (item, i) {
        var ans = item.abandoned ? "（放弃作答）" : (item.answer || "（未作答）");
        var fus = Array.isArray(item.follow_ups) ? item.follow_ups : [];
        var fuHtml = fus.map(function (f) {
          /* 兼容旧缓存报告：follow_ups 曾是字符串数组（只有追问问题、无回答）。
             新报告是 { question, answer } 对象。两种都能显示，避免追问回顾为空。 */
          if (typeof f === "string") {
            return "<p><strong>追问：</strong>" + esc(f) + "</p>";
          }
          var fq = f.question || f.follow_up_text || "";
          var fa = f.answer || "";
          return "<p><strong>追问：</strong>" + esc(fq) + "</p><p><strong>回答：</strong>" + esc(fa) + "</p>";
        }).join("");
        return "<details class=\"qa-item\"><summary>Q" + (i + 1) + " · " + esc(item.question) + "</summary>" +
          "<div class=\"qa-body\"><p><strong>我的回答：</strong>" + esc(ans) + "</p>" + fuHtml + "</div></details>";
      }).join("");
    }
    panel.innerHTML = html;
  }

  function bindActions() {
    var homeBtn = document.getElementById("homeBtn");
    var againBtn = document.getElementById("againBtn");
    var exportBtn = document.getElementById("exportBtn");
    var backToHistoryBtn = document.getElementById("backToHistoryBtn");

    /* 从历史列表点进来的报告（地址带 from=history）：
       不再显示「返回首页 / 再面一次」，只留「返回历史报告」+「导出报告」。
       这样不会把看历史的人误送回刚面完的流程里。 */
    var fromHistory = params.get("from") === "history";
    if (fromHistory) {
      if (homeBtn) homeBtn.hidden = true;
      if (againBtn) againBtn.hidden = true;
      if (backToHistoryBtn) {
        backToHistoryBtn.hidden = false;
        backToHistoryBtn.addEventListener("click", function () {
          location.href = "index.html?mode=history";
        });
      }
    }

    /* 返回首页：回主菜单 */
    if (homeBtn) {
      homeBtn.addEventListener("click", function () { location.href = "index.html"; });
    }
    /* 再面一次：直接进首页的「选岗位」界面（不是回主菜单） */
    if (againBtn) {
      againBtn.addEventListener("click", function () { location.href = "index.html?mode=positions"; });
    }
    /* 导出报告：走浏览器打印 */
    if (exportBtn) {
      exportBtn.addEventListener("click", function () { window.print(); });
    }
  }

  /* ---------- 生成报告的等待界面 ----------
     报告页的骨架里写着「3.5 分 / 作答 7 / 8 题」这类示例值，而生成报告要十几秒。
     这段时间必须整页盖住，否则学生会把示例值当成自己的成绩 —— 实测已经误解过。
     计时器除了给个反馈，还在 20 秒时把「可能卡住」的出口放出来，避免干等。 */
  var waitedSeconds = 0;
  var waitTimer = null;

  function startWaiting() {
    var timerEl = document.getElementById("waitingTimer");
    waitTimer = setInterval(function () {
      waitedSeconds += 1;
      if (timerEl) timerEl.textContent = "已等待 " + waitedSeconds + " 秒";
      if (waitedSeconds === 20) {
        var mask = document.getElementById("reportWaiting");
        var text = document.getElementById("waitingText");
        if (mask) mask.classList.add("is-stuck");
        if (text) {
          text.textContent = "比平时慢一些，AI 还在逐题评分。可以继续等，也可以返回首页稍后在「历史记录」里看这份报告。";
        }
      }
    }, 1000);
  }

  function stopWaitingTimer() {
    if (waitTimer) { clearInterval(waitTimer); waitTimer = null; }
  }

  function hideWaiting() {
    stopWaitingTimer();
    document.body.classList.remove("is-report-loading");
    var mask = document.getElementById("reportWaiting");
    if (!mask) return;
    mask.classList.add("is-fading");
    setTimeout(function () { mask.classList.add("is-hidden"); }, 250);
  }

  /**
   * 打不开报告时，把等待界面改成错误态。
   *
   * <p>注意不要顺手把骨架露出来：那里面是示例分数，比一句「打不开」更容易误导人。</p>
   *
   * @param {string} msg 给用户看的原因
   */
  function failWaiting(msg) {
    stopWaitingTimer();
    var mask = document.getElementById("reportWaiting");
    var title = mask ? mask.querySelector(".waiting-title") : null;
    var spinner = mask ? mask.querySelector(".waiting-spinner") : null;
    var text = document.getElementById("waitingText");
    var timerEl = document.getElementById("waitingTimer");
    if (spinner) spinner.style.display = "none";
    if (title) title.textContent = "报告没能打开";
    if (text) text.textContent = msg;
    if (timerEl) timerEl.textContent = "";
    if (mask) mask.classList.add("is-stuck");
  }

  function bindWaitingActions() {
    var homeBtn = document.getElementById("waitingHome");
    var retryBtn = document.getElementById("waitingRetry");
    if (homeBtn) {
      homeBtn.addEventListener("click", function () { location.href = "index.html"; });
    }
    if (retryBtn) {
      retryBtn.addEventListener("click", function () { location.reload(); });
    }
  }

  function loadReport() {
    window.API.getReport(sid).then(function (d) {
      if (!d) {
        failWaiting("报告返回为空，可能是这场面试的会话已经失效。");
        return;
      }
      renderSummary(d);
      renderDims(d);
      renderHighlights(d);
      renderReferences(d);
      renderQa(d);
      hideWaiting();
    }).catch(function (e) {
      var reason = (e && e.message) ? e.message : "网络异常";
      failWaiting("加载失败：" + reason + "。可以点「再试一次」，报告已经生成过的话会秒开。");
    });
  }

  function init() {
    bindActions();
    bindWaitingActions();
    startWaiting();
    if (!sid) {
      failWaiting("地址里没有会话 id，请从首页重新开始一场面试。");
      return;
    }
    try {
      loadReport();
    } catch (e) {
      failWaiting("页面脚本没加载完整：" + ((e && e.message) || "未知错误"));
    }
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", init);
  } else {
    init();
  }
})();
