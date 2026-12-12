/* home.js —— 首页接线：状态条 + 岗位卡从真实接口读取 */
(function () {
  "use strict";

  var statusBar = document.getElementById("statusBar");
  var statusText = document.getElementById("statusText");
  var grid = document.getElementById("positionGrid");
  var emptyTip = document.getElementById("emptyTip");

  function setStatus(text, cls) {
    statusText.textContent = text;
    statusBar.className = "status-bar " + cls;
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

  function init() {
    window.API.getPing().then(function (r) {
      var ok = !!(r && r.llm_ok);
      setStatus(ok ? "服务正常" : "AI 服务异常", ok ? "is-ok" : "is-warn");
    }).catch(function () {
      setStatus("服务不可用", "is-error");
    });

    window.API.getPositions().then(function (data) {
      renderPositions(data);
    }).catch(function () {
      emptyTip.hidden = false;
      emptyTip.textContent = "岗位加载失败，请稍后重试";
    });
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", init);
  } else {
    init();
  }
})();
