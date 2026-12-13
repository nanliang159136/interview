/* home.js —— 首页接线：模式切换 + 状态条 + 岗位卡 + 最近成绩 */
(function () {
  "use strict";

  var statusBar = document.getElementById("statusBar");
  var statusText = document.getElementById("statusText");
  var grid = document.getElementById("positionGrid");
  var emptyTip = document.getElementById("emptyTip");

  var modeView = document.getElementById("modeView");
  var positionsView = document.getElementById("positionsView");
  var backBtn = document.getElementById("backBtn");
  var recentSection = document.getElementById("recentSection");
  var recentCard = document.getElementById("recentCard");

  function setStatus(text, cls) {
    statusText.textContent = text;
    statusBar.className = "status-bar " + cls;
  }

  /* ---------- 模式切换：主菜单 <-> 岗位选择 ---------- */
  var startCard = document.querySelector("[data-action='start']");
  if (startCard) {
    startCard.addEventListener("click", function () {
      modeView.hidden = true;
      positionsView.hidden = false;
      window.scrollTo(0, 0);
    });
  }
  if (backBtn) {
    backBtn.addEventListener("click", function () {
      positionsView.hidden = true;
      modeView.hidden = false;
      window.scrollTo(0, 0);
    });
  }

  /* 从报告页点「再面一次」会带 ?mode=positions，直接进选岗位界面 */
  var urlMode = new URLSearchParams(location.search).get("mode");
  if (urlMode === "positions" && modeView && positionsView) {
    modeView.hidden = true;
    positionsView.hidden = false;
  }

  /* 第二批功能占位：点了给个明确提示，不做成"死按钮" */
  ["history", "match"].forEach(function (action) {
    var el = document.querySelector("[data-action='" + action + "']");
    if (!el) return;
    el.addEventListener("click", function () {
      var name = action === "history" ? "历史报告" : "简历匹配";
      alert(name + "功能正在制作中，第二批上线～ 敬请期待 🐾");
    });
  });

  /* ---------- ISO 时间 -> MM-DD HH:mm ---------- */
  function formatCreated(iso) {
    if (!iso || typeof iso !== "string") return "";
    var m = iso.match(/^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})/);
    if (!m) return iso;
    return m[2] + "-" + m[3] + " " + m[4] + ":" + m[5];
  }

  /* ---------- 最近一次成绩卡（便当盒小格） ---------- */
  /* 没有成绩 / 接口暂时连不上时的占位卡，保证这一块始终可见 */
  function renderRecentPlaceholder(text) {
    if (!recentSection) return;
    recentSection.hidden = false;
    recentCard.innerHTML =
      '<div class="recent-card-inner">' +
        '<span class="recent-mini-label">' + esc(text) + '</span>' +
      '</div>';
  }

  function renderRecent(data) {
    var list = (data && data.sessions) || [];
    if (!list.length) {
      renderRecentPlaceholder("还没有面试记录，先去练一次吧～");
      return;
    }
    var latest = list[0];
    var score = (latest.overall === null || latest.overall === undefined)
      ? "--" : Number(latest.overall).toFixed(1);
    recentSection.hidden = false;
    recentCard.innerHTML =
      '<div class="recent-card-inner">' +
        '<span class="recent-mini-label">最近一次 · ' + esc(latest.position_name || "面试") + '</span>' +
        '<div class="recent-mini-score">' + score + '<span style="font-size:13px;color:var(--text-muted);font-weight:400"> / 5.0</span></div>' +
        '<div class="recent-mini-meta">' + formatCreated(latest.created_at) + '</div>' +
      '</div>';
  }

  function esc(s) {
    return String(s == null ? "" : s)
      .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;").replace(/'/g, "&#39;");
  }

  function renderPositions(data) {
    var list = (data && data.positions) || [];
    grid.innerHTML = "";
    if (!list.length) {
      emptyTip.hidden = false;
      return;
    }
    emptyTip.hidden = true;

    list.forEach(function (p) {
      var card = document.createElement("article");
      card.className = "position-card";

      var h2 = document.createElement("h2");
      h2.textContent = p.name;

      var desc = document.createElement("p");
      desc.className = "desc";
      desc.textContent = p.description || "";

      var ul = document.createElement("ul");
      ul.className = "focus-list";
      (p.focus || []).forEach(function (f) {
        var li = document.createElement("li");
        li.textContent = f;
        ul.appendChild(li);
      });

      var btn = document.createElement("button");
      btn.className = "btn btn-primary";
      btn.type = "button";
      btn.textContent = "开始模拟面试";
      btn.addEventListener("click", function () {
        btn.disabled = true;
        btn.textContent = "正在创建…";
        window.API.createSession(p.id).then(function (r) {
          location.href = "interview.html?sid=" +
            encodeURIComponent(r.session_id) + "&pos=" + encodeURIComponent(p.id);
        }).catch(function (e) {
          btn.disabled = false;
          btn.textContent = "开始模拟面试";
          alert("创建会话失败：" + e.message);
        });
      });

      card.appendChild(h2);
      card.appendChild(desc);
      card.appendChild(ul);
      card.appendChild(btn);
      grid.appendChild(card);
    });
  }

  /* ---------- 顶部状态条：AI 服务是否可用 ----------
     后端已经自带「失败再试一次」，这里再加一层：如果还是判失败，不立刻报红，
     等过失败缓存（5 秒）再查一遍。原因是这类抖动多为瞬时网络问题，
     当场就跳「AI 服务异常」会把人吓一跳（答辩现场尤其难看）。 */
  var PROBE_RETRY_DELAY = 5500;

  function probeLlm(attempt) {
    window.API.getPing().then(function (r) {
      var ok = !!(r && r.llm_ok);
      if (!ok && attempt === 0) {
        setStatus("正在检测 AI 服务…", "is-warn");
        setTimeout(function () { probeLlm(1); }, PROBE_RETRY_DELAY);
        return;
      }
      setStatus(ok ? "服务正常" : "AI 服务异常", ok ? "is-ok" : "is-warn");
    }).catch(function () {
      if (attempt === 0) {
        setStatus("正在检测 AI 服务…", "is-warn");
        setTimeout(function () { probeLlm(1); }, PROBE_RETRY_DELAY);
        return;
      }
      setStatus("服务不可用", "is-error");
    });
  }

  function init() {
    probeLlm(0);

    window.API.getPositions().then(function (data) {
      renderPositions(data);
    }).catch(function () {
      emptyTip.hidden = false;
      emptyTip.textContent = "岗位加载失败，请稍后重试";
    });

    /* 最近成绩：接口失败也显示占位卡，保证这一块不再消失 */
    if (window.API.getSessions) {
      window.API.getSessions(20).then(renderRecent).catch(function () {
        renderRecentPlaceholder("最近成绩暂时读不到，等后端连上会自动显示～");
      });
    } else {
      renderRecentPlaceholder("还没有面试记录，先去练一次吧～");
    }
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", init);
  } else {
    init();
  }
})();
