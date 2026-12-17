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
      showView(positionsView);
    });
  }
  if (backBtn) {
    backBtn.addEventListener("click", function () {
      positionsView.hidden = true;
      modeView.hidden = false;
      syncViewBg();
      window.scrollTo(0, 0);
    });
  }

  /* 从报告页点「再面一次」会带 ?mode=positions，直接进选岗位界面 */
  var urlMode = new URLSearchParams(location.search).get("mode");
  if (urlMode === "positions" && modeView && positionsView) {
    modeView.hidden = true;
    positionsView.hidden = false;
  }
  syncViewBg();

  /* ============================================================
     历史报告 / 简历匹配 两个功能视图
     ============================================================ */
  var historyView = document.getElementById("historyView");
  var historyList = document.getElementById("historyList");
  var historyEmpty = document.getElementById("historyEmpty");
  var historyBackBtn = document.getElementById("historyBackBtn");
  var historyCard = document.querySelector("[data-action='history']");

  /* 时间段标签：今天 / 昨天 / 更早，让列表有层次 */
  function dayLabel(iso) {
    if (!iso) return "";
    var d = new Date(iso.replace(/-/g, "/"));
    var now = new Date();
    var today = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
    var that = new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
    var diff = (today - that) / 86400000;
    if (diff === 0) return "今天";
    if (diff === 1) return "昨天";
    return formatCreated(iso);
  }

  function renderHistory(data) {
    var list = (data && data.sessions) || [];
    historyList.innerHTML = "";
    if (!list.length) {
      historyEmpty.hidden = false;
      return;
    }
    historyEmpty.hidden = true;

    list.forEach(function (item) {
      var row = document.createElement("a");
      row.className = "history-item";
      /* 带 from=history，报告页据此切到「返回历史报告 / 导出报告」那套按钮 */
      row.href = "report.html?sid=" + encodeURIComponent(item.session_id) + "&from=history";

      var score = (item.overall === null || item.overall === undefined)
        ? "--" : Number(item.overall).toFixed(1);

      row.innerHTML =
        '<div class="hi-left">' +
          '<div class="hi-title">' + esc(item.position_name) + '</div>' +
          '<div class="hi-meta">' + dayLabel(item.created_at) +
            ' · 作答 ' + item.answered_count + "/" + item.total_count + ' 题' +
          '</div>' +
        '</div>' +
        '<div class="hi-right">' +
          '<span class="hi-score">' + score + '</span>' +
          '<span class="hi-unit">/5.0</span>' +
        '</div>';

      historyList.appendChild(row);
    });
  }

  /* 背景插画层：四个视图各有一张全屏背景，只显示当前视图对应的那张
     （SVG 元素没有 hidden 属性映射，得手动加/删 hidden attribute） */
  function syncViewBg() {
    var active = "home";
    if (positionsView && !positionsView.hidden) active = "positions";
    else if (typeof historyView !== "undefined" && historyView && !historyView.hidden) active = "history";
    else if (typeof matchView !== "undefined" && matchView && !matchView.hidden) active = "match";

    var map = { home: "bgHome", positions: "bgPositions", history: "bgHistory", match: "bgMatch" };
    for (var key in map) {
      var el = document.getElementById(map[key]);
      if (!el) continue;
      if (key === active) el.removeAttribute("hidden");
      else el.setAttribute("hidden", "");
    }
  }

  function showView(view) {
    modeView.hidden = view !== modeView;
    if (positionsView) positionsView.hidden = view !== positionsView;
    if (historyView) historyView.hidden = view !== historyView;
    if (typeof matchView !== "undefined" && matchView) matchView.hidden = view !== matchView;
    view.hidden = false;
    syncViewBg();
    window.scrollTo(0, 0);
  }

  function openHistory() {
    showView(historyView);
    historyList.innerHTML = '<p class="loading-tip">加载中…</p>';
    historyEmpty.hidden = true;
    window.API.getSessions(20).then(renderHistory).catch(function (e) {
      historyList.innerHTML = '<p class="empty-tip">加载失败：' + esc(e.message) + '</p>';
    });
  }

  if (historyCard) {
    historyCard.addEventListener("click", openHistory);
  }
  if (historyBackBtn) {
    historyBackBtn.addEventListener("click", function () {
      historyView.hidden = true;
      modeView.hidden = false;
      syncViewBg();
      window.scrollTo(0, 0);
    });
  }

  /* ---------- 简历匹配视图 ---------- */
  var matchView = document.getElementById("matchView");
  var matchCard = document.querySelector("[data-action='match']");
  var matchBackBtn = document.getElementById("matchBackBtn");
  var resumeInput = document.getElementById("resumeInput");
  var matchBtn = document.getElementById("matchBtn");
  var matchHint = document.getElementById("matchHint");
  var matchResult = document.getElementById("matchResult");

  var MIN_RESUME = 10;
  var MAX_RESUME = 2000;

  function renderMatchResult(d) {
    /* 后端在简历与技术岗都不匹配时返回 matched=false / recommended 空串。
       这时根本没有任何岗位：不显示"推荐岗位"、岗位名、匹配度、备选，
       也不给"用这个岗位面试"按钮——否则点了会创建出没有对应题库的会话。 */
    var notMatched = (d.matched === false) || !d.recommended;

    if (notMatched) {
      matchResult.hidden = false;
      matchResult.innerHTML =
        '<div class="match-card">' +
          '<p class="match-label">匹配结果</p>' +
          '<h2 class="match-position match-position--none">暂无合适的岗位</h2>' +
          '<p class="match-hint">简历中未检测到相关技术经历，先回首页挑个岗位练练手吧～</p>' +
        '</div>';
      return;
    }

    var pct = Math.round((d.confidence == null ? 0 : d.confidence) * 100);
    var alts = (d.alternatives || []).map(function (a) {
      return '<li><strong>' + esc(a.position_name) + '</strong>' + esc(a.reason) + '</li>';
    }).join("");

    matchResult.hidden = false;
    matchResult.innerHTML =
      '<div class="match-card">' +
        '<p class="match-label">推荐岗位</p>' +
        '<h2 class="match-position">' + esc(d.position_name) + '</h2>' +
        '<p class="match-reason">' + esc(d.reason) + '</p>' +
        '<div class="match-conf">' +
          '<span>匹配度 ' + pct + '%</span>' +
          '<div class="match-bar"><div class="match-bar-fill" style="width:' + pct + '%"></div></div>' +
        '</div>' +
        (alts
          ? '<div class="match-alt"><p>也可以考虑：</p><ul>' + alts + '</ul></div>'
          : '') +
        '<button class="btn btn-primary" id="matchStartBtn" type="button">用这个岗位面试</button>' +
      '</div>';

    var startBtn = document.getElementById("matchStartBtn");
    if (startBtn) {
      startBtn.addEventListener("click", function () {
        startBtn.disabled = true;
        startBtn.textContent = "正在创建面试…";
        window.API.createSession(d.recommended).then(function (s) {
          location.href = "interview.html?sid=" + encodeURIComponent(s.session_id);
        }).catch(function (e) {
          startBtn.disabled = false;
          startBtn.textContent = "用这个岗位面试";
          alert("创建面试失败：" + e.message);
        });
      });
    }
  }

  if (matchCard) {
    matchCard.addEventListener("click", function () {
      showView(matchView);
    });
  }
  if (matchBackBtn) {
    matchBackBtn.addEventListener("click", function () {
      matchView.hidden = true;
      modeView.hidden = false;
      syncViewBg();
      window.scrollTo(0, 0);
    });
  }

  if (matchBtn) {
    matchBtn.addEventListener("click", function () {
      var text = resumeInput.value.trim();
      if (text.length < MIN_RESUME) {
        alert("简历太短了，多写几句吧（至少 " + MIN_RESUME + " 字）");
        return;
      }
      if (text.length > MAX_RESUME) {
        alert("简历太长了，请精简到 " + MAX_RESUME + " 字以内");
        return;
      }

      matchBtn.disabled = true;
      matchHint.textContent = "正在分析，大约 2~3 秒…";
      matchResult.hidden = true;

      window.API.matchResume(text).then(function (d) {
        matchHint.textContent = "";
        matchBtn.disabled = false;
        renderMatchResult(d);
      }).catch(function (e) {
        matchHint.textContent = "分析失败：" + e.message;
        matchBtn.disabled = false;
      });
    });
  }

  /* ============================================================
     简历导入：图片 OCR / txt / pdf / docx → 转成文字填进输入框
     ------------------------------------------------------------
     后端 /api/match 只收 1~2000 字的纯文本，没有文件解析接口，
     所以在前端把文件转成文字，让用户核对修改后再点「帮我判断」。
     OCR / PDF / Word 解析库都走 CDN 按需加载（第一次用才下载），
     加载失败只提示、不影响手打文字。
     ============================================================ */
  var importHint = document.getElementById("importHint");
  var importImageBtn = document.getElementById("importImageBtn");
  var importFileBtn = document.getElementById("importFileBtn");
  var imageFileInput = document.getElementById("imageFileInput");
  var docFileInput = document.getElementById("docFileInput");

  var CDN_TESSERACT = "https://cdn.jsdelivr.net/npm/tesseract.js@5.1.1/dist/tesseract.min.js";
  var CDN_PDFJS = "https://cdn.jsdelivr.net/npm/pdfjs-dist@3.11.174/build/pdf.min.js";
  var CDN_PDFJS_WORKER = "https://cdn.jsdelivr.net/npm/pdfjs-dist@3.11.174/build/pdf.worker.min.js";
  var CDN_MAMMOTH = "https://cdn.jsdelivr.net/npm/mammoth@1.6.0/mammoth.browser.min.js";

  var scriptCache = {};

  function loadScriptOnce(url) {
    if (!scriptCache[url]) {
      scriptCache[url] = new Promise(function (resolve, reject) {
        var s = document.createElement("script");
        s.src = url;
        s.onload = function () { resolve(); };
        s.onerror = function () {
          if (s.parentNode) s.parentNode.removeChild(s);
          delete scriptCache[url];
          reject(new Error("识别组件加载失败"));
        };
        document.head.appendChild(s);
      });
    }
    return scriptCache[url];
  }

  function setImportHint(text, cls) {
    if (!importHint) return;
    importHint.textContent = text;
    importHint.className = "import-hint" + (cls ? " " + cls : "");
  }

  function cleanResumeText(raw) {
    return String(raw || "")
      .replace(/\r\n?/g, "\n")
      .split("\n")
      .map(function (line) { return line.replace(/[ \t\u00A0]+/g, " ").trim(); })
      .join("\n")
      .replace(/\n{3,}/g, "\n\n")
      .trim();
  }

  /* 把识别/解析出来的文字填进输入框（已有内容就接在后面），
     超过 2000 字按后端限制截断。返回是否填入了内容。 */
  function fillResume(text, sourceLabel) {
    var clean = cleanResumeText(text);
    if (!clean) return false;

    var cur = resumeInput.value.trim();
    var merged = cur ? cur + "\n" + clean : clean;
    var truncated = merged.length > MAX_RESUME;
    if (truncated) merged = merged.slice(0, MAX_RESUME);

    resumeInput.value = merged;
    matchResult.hidden = true; /* 内容变了，旧的匹配结果先收起来 */

    var done = "已从" + sourceLabel + "填入" + (truncated ? "（超过 2000 字，已截取前 2000 字）" : "");
    if (sourceLabel === "图片") {
      setImportHint(done + "，识别可能有小错，请核对后再点「帮我判断」", "is-ok");
    } else {
      setImportHint(done + "，请核对后再点「帮我判断」", "is-ok");
    }
    return true;
  }

  /* ---------- 图片：OCR 识别文字 ---------- */
  var TESSERACT_STATUS = {
    "loading tesseract core": "正在加载识别引擎…",
    "initializing tesseract": "正在初始化识别引擎…",
    "loading language traineddata": "正在下载中文识别数据（首次较慢）…",
    "initializing api": "正在准备识别…",
    "recognizing text": "正在识别图片里的文字"
  };

  function parseImage(file) {
    if (file.size > 10 * 1024 * 1024) {
      setImportHint("图片太大了（超过 10MB），压缩一下再试吧", "is-error");
      return;
    }
    setImportHint("正在准备图片识别…", "is-working");
    loadScriptOnce(CDN_TESSERACT).then(function () {
      return window.Tesseract.recognize(file, "chi_sim+eng", {
        logger: function (m) {
          if (!m || !m.status) return;
          var label = TESSERACT_STATUS[m.status];
          if (!label) return;
          var pct = (m.status === "recognizing text") ? " " + Math.round((m.progress || 0) * 100) + "%" : "";
          setImportHint(label + pct, "is-working");
        }
      });
    }).then(function (res) {
      var text = res && res.data ? res.data.text : "";
      if (!fillResume(text, "图片")) {
        setImportHint("没从图片里认出文字，换一张清晰点的截图试试，或直接粘贴文字", "is-error");
      }
    }).catch(function () {
      setImportHint("图片识别没成功（可能是网络加载不了识别组件），稍后再试，或直接粘贴文字", "is-error");
    });
  }

  /* ---------- PDF：提取文字层 ---------- */
  function extractPdfPages(pdf, num, acc) {
    if (num > pdf.numPages) return Promise.resolve(acc.join("\n"));
    return pdf.getPage(num).then(function (page) {
      return page.getTextContent();
    }).then(function (tc) {
      var line = (tc.items || []).map(function (it) { return it.str || ""; }).join(" ");
      acc.push(line);
      return extractPdfPages(pdf, num + 1, acc);
    });
  }

  function parsePdf(file) {
    setImportHint("正在读取 PDF…", "is-working");
    return file.arrayBuffer().then(function (buf) {
      return loadScriptOnce(CDN_PDFJS).then(function () {
        window.pdfjsLib.GlobalWorkerOptions.workerSrc = CDN_PDFJS_WORKER;
        return window.pdfjsLib.getDocument({ data: buf }).promise;
      });
    }).then(function (pdf) {
      return extractPdfPages(pdf, 1, []);
    });
  }

  /* ---------- Word（.docx）：提取纯文本 ---------- */
  function parseDocx(file) {
    setImportHint("正在读取 Word 文档…", "is-working");
    return file.arrayBuffer().then(function (buf) {
      return loadScriptOnce(CDN_MAMMOTH).then(function () {
        return window.mammoth.extractRawText({ arrayBuffer: buf });
      });
    }).then(function (r) {
      return (r && r.value) || "";
    });
  }

  function handleImportFile(file) {
    if (!file) return;
    var name = (file.name || "").toLowerCase();
    var type = (file.type || "").toLowerCase();

    if (type.indexOf("image/") === 0 || /\.(png|jpe?g|webp|bmp)$/.test(name)) {
      parseImage(file);
      return;
    }
    if (/\.(txt|md)$/.test(name) || type.indexOf("text/") === 0) {
      setImportHint("正在读取文本文件…", "is-working");
      file.text().then(function (text) {
        if (!fillResume(text, "文本文件")) setImportHint("这个文本文件里没有内容～", "is-error");
      }).catch(function () {
        setImportHint("读取文件失败，请重试", "is-error");
      });
      return;
    }
    if (/\.pdf$/.test(name) || type === "application/pdf") {
      parsePdf(file).then(function (text) {
        if (!fillResume(text, "PDF")) {
          setImportHint("这份 PDF 没提取到文字（可能是扫描版），可以截图后用「添加图片」识别", "is-error");
        }
      }).catch(function () {
        setImportHint("PDF 解析失败，换个文件或直接粘贴文字吧", "is-error");
      });
      return;
    }
    if (/\.docx$/.test(name)) {
      parseDocx(file).then(function (text) {
        if (!fillResume(text, "Word 文档")) setImportHint("Word 文档里没读到文字，换个文件试试", "is-error");
      }).catch(function () {
        setImportHint("Word 解析失败，可以另存为 PDF 或 txt 再试", "is-error");
      });
      return;
    }
    if (/\.doc$/.test(name)) {
      setImportHint("旧版 .doc 暂不支持，请在 Word 里另存为 .docx 或 PDF 再导入", "is-error");
      return;
    }
    setImportHint("不支持这种文件，支持图片 / txt / pdf / docx", "is-error");
  }

  function bindImport() {
    if (importImageBtn && imageFileInput) {
      importImageBtn.addEventListener("click", function () {
        imageFileInput.value = "";
        imageFileInput.click();
      });
      imageFileInput.addEventListener("change", function () {
        if (imageFileInput.files && imageFileInput.files[0]) handleImportFile(imageFileInput.files[0]);
      });
    }
    if (importFileBtn && docFileInput) {
      importFileBtn.addEventListener("click", function () {
        docFileInput.value = "";
        docFileInput.click();
      });
      docFileInput.addEventListener("change", function () {
        if (docFileInput.files && docFileInput.files[0]) handleImportFile(docFileInput.files[0]);
      });
    }
    /* 也可以把文件直接拖进输入框 */
    if (resumeInput) {
      resumeInput.addEventListener("dragover", function (e) {
        e.preventDefault();
        resumeInput.classList.add("is-dragover");
      });
      resumeInput.addEventListener("dragleave", function () {
        resumeInput.classList.remove("is-dragover");
      });
      resumeInput.addEventListener("drop", function (e) {
        e.preventDefault();
        resumeInput.classList.remove("is-dragover");
        var f = e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files[0];
        if (f) handleImportFile(f);
      });
    }
  }
  bindImport();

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

    /* 从历史报告点「返回历史报告」回来时带 ?mode=history，直接展开列表，
       不用再回主菜单点一次「历史报告」卡片 */
    if (urlMode === "history" && historyView) {
      openHistory();
    }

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
