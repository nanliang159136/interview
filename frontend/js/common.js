/* ============================================================
   common.js —— 全站共用：主题切换 + 首次引导 + 设置弹窗 + 小猫吉祥物
   ------------------------------------------------------------
   纯前端，不依赖后端，不用 localStorage 之外的任何存储。
   挂到 window.Common，三个页面都引它。
   用 localStorage 记住"看过引导没""选了什么主题"，下次打开自动生效。
   ============================================================ */

window.Common = (function () {
  "use strict";

  var THEME_KEY = "interview_theme";
  var GUIDE_KEY = "interview_guide_seen";

  /* 四套主题：蓝色 / 深色 / 暮色紫 / 橙色（名称与顺序固定） */
  var THEMES = [
    { id: "blue",  name: "蓝色", desc: "默认 · 清爽" },
    { id: "dark",  name: "深色", desc: "护眼 · 夜间" },
    { id: "mauve", name: "暮色紫", desc: "沉静 · 优雅" },
    { id: "warm",  name: "橙色", desc: "温暖 · 活力" }
  ];

  /* ---------- 本地存储小工具（隐私模式会抛错，兜住） ---------- */
  function lsGet(key) {
    try { return localStorage.getItem(key); } catch (e) { return null; }
  }
  function lsSet(key, val) {
    try { localStorage.setItem(key, val); } catch (e) { /* 忽略 */ }
  }

  /* ---------- 主题切换 ---------- */
  function currentTheme() {
    var t = lsGet(THEME_KEY);
    return t || "blue";
  }

  function applyTheme(id) {
    var root = document.documentElement;
    root.setAttribute("data-theme", id);
    lsSet(THEME_KEY, id);
    syncThemeButtons();
  }

  function syncThemeButtons() {
    var cur = currentTheme();
    var btns = document.querySelectorAll(".theme-choice");
    btns.forEach(function (b) {
      if (b.getAttribute("data-theme-id") === cur) {
        b.classList.add("is-active");
        b.setAttribute("aria-pressed", "true");
      } else {
        b.classList.remove("is-active");
        b.setAttribute("aria-pressed", "false");
      }
    });
  }

  /* ---------- 弹窗基础：遮罩 + 面板 ---------- */
  function ensureOverlay() {
    var ov = document.getElementById("commonOverlay");
    if (ov) return ov;
    ov = document.createElement("div");
    ov.className = "common-overlay";
    ov.id = "commonOverlay";
    ov.hidden = true;
    ov.innerHTML =
      '<div class="common-dialog" id="commonDialog" role="dialog" aria-modal="true"></div>';
    document.body.appendChild(ov);
    ov.addEventListener("click", function (e) {
      if (e.target === ov) closeDialog();
    });
    return ov;
  }

  function openDialog(html) {
    var ov = ensureOverlay();
    var dlg = document.getElementById("commonDialog");
    dlg.innerHTML = html;
    ov.hidden = false;
    document.body.classList.add("no-scroll");
    var closeBtn = dlg.querySelector("[data-close]");
    if (closeBtn) closeBtn.addEventListener("click", closeDialog);
    return dlg;
  }

  function closeDialog() {
    var ov = document.getElementById("commonOverlay");
    if (ov) { ov.hidden = true; }
    document.body.classList.remove("no-scroll");
  }

  /* ---------- 首次使用引导（三步） ---------- */
  var GUIDE_STEPS = [
    {
      kicker: "第一步 · 认识一下",
      title: "嗨，我是小面 🐾",
      body: "这个网站能帮你练面试：AI 扮演面试官提问，你打字或说话回答，结束后给你一份评分报告。别紧张，我们一步步来。",
      cat: "wave"
    },
    {
      kicker: "第二步 · 怎么玩",
      title: "选岗位 → 答题 → 看报告",
      body: "首页点「开始面试」选一个岗位；答题时 AI 会根据你的回答追问；答完自动生成四维评分报告，还能打印保存。",
      cat: "happy"
    },
    {
      kicker: "第三步 · 一些小提醒",
      title: "这些地方你可能用得上",
      body: "右下角的齿轮能换主题色、重看这份说明、给我们提建议；「历史报告」能回看以前的成绩。准备好了就开始吧！",
      cat: "ok"
    }
  ];
  var guideStep = 0;

  function showGuideStep() {
    var s = GUIDE_STEPS[guideStep];
    var dots = GUIDE_STEPS.map(function (_, i) {
      return '<span class="guide-dot' + (i === guideStep ? " is-on" : "") + '"></span>';
    }).join("");
    var dlg = openDialog(
      '<button class="dialog-x" type="button" data-close aria-label="关闭">×</button>' +
      '<div class="guide-cat">' + catFace(s.cat) + '</div>' +
      '<div class="guide-kicker">' + s.kicker + '</div>' +
      '<h2 class="guide-title">' + s.title + '</h2>' +
      '<p class="guide-body">' + s.body + '</p>' +
      '<div class="guide-dots">' + dots + '</div>' +
      '<div class="guide-actions">' +
      '<button class="btn btn-ghost" id="guideSkip" type="button">跳过</button>' +
      '<button class="btn btn-primary" id="guideNext" type="button">' +
      (guideStep === GUIDE_STEPS.length - 1 ? "开始使用" : "下一步 →") +
      '</button></div>'
    );
    document.getElementById("guideSkip").addEventListener("click", function () {
      lsSet(GUIDE_KEY, "1"); closeDialog();
    });
    document.getElementById("guideNext").addEventListener("click", function () {
      if (guideStep === GUIDE_STEPS.length - 1) {
        lsSet(GUIDE_KEY, "1"); closeDialog();
      } else {
        guideStep += 1; showGuideStep();
      }
    });
  }

  function openGuide() {
    guideStep = 0;
    showGuideStep();
  }

  function catFace(mood) {
    var eye = (mood === "happy")
      ? '<path d="M53 78 Q58 72 63 78 M97 78 Q102 72 107 78" fill="none" stroke="var(--cat-eye)" stroke-width="2.4" stroke-linecap="round"/>'
      : '<circle cx="58" cy="78" r="6" fill="var(--cat-eye)"/><circle cx="102" cy="78" r="6" fill="var(--cat-eye)"/>' +
        '<circle cx="56" cy="75" r="2" fill="#fff"/><circle cx="100" cy="75" r="2" fill="#fff"/>';
    var mouth = (mood === "ok")
      ? '<path d="M74 96 Q80 100 86 96" fill="none" stroke="var(--cat-eye)" stroke-width="2" stroke-linecap="round"/>'
      : '<path d="M75 95 L80 100 L85 95 Z" fill="var(--cat-cheek)"/>';
    return '<svg viewBox="0 0 160 130" class="guide-cat-svg" aria-hidden="true">' +
      '<path d="M34 58 L40 18 L70 44 Z" fill="var(--cat-body)"/>' +
      '<path d="M126 58 L120 18 L90 44 Z" fill="var(--cat-body)"/>' +
      '<path d="M42 52 L45 30 L62 46 Z" fill="var(--cat-inner)"/>' +
      '<path d="M118 52 L115 30 L98 46 Z" fill="var(--cat-inner)"/>' +
      '<ellipse cx="80" cy="84" rx="56" ry="50" fill="var(--cat-body)"/>' +
      eye +
      '<ellipse cx="46" cy="96" rx="10" ry="6" fill="var(--cat-cheek)"/>' +
      '<ellipse cx="114" cy="96" rx="10" ry="6" fill="var(--cat-cheek)"/>' +
      mouth + '</svg>';
  }

  /* ---------- 设置弹窗 ---------- */
  function openSettings() {
    var themeHtml = THEMES.map(function (t) {
      return '<button class="theme-choice" type="button" data-theme-id="' + t.id + '">' +
        '<span class="theme-swatch swatch-' + t.id + '"></span>' +
        '<span class="theme-name">' + t.name + '</span>' +
        '<span class="theme-desc">' + t.desc + '</span>' +
        '</button>';
    }).join("");

    var dlg = openDialog(
      '<div class="settings-head">' +
      '<h2>设置</h2>' +
      '<button class="dialog-x" type="button" data-close aria-label="关闭">×</button>' +
      '</div>' +
      '<div class="settings-section">' +
      '<h3>界面颜色</h3>' +
      '<p class="settings-hint">换个颜色，三个页面一起变。</p>' +
      '<div class="theme-grid">' + themeHtml + '</div>' +
      '</div>' +
      '<div class="settings-section">' +
      '<h3>帮助与反馈</h3>' +
      '<div class="settings-links">' +
      '<button class="settings-link" id="btnShowGuide" type="button"><span>📖</span> 使用说明（再看一遍）</button>' +
      '<button class="settings-link" id="btnShowAbout" type="button"><span>ℹ️</span> 关于这个网站</button>' +
      '<button class="settings-link" id="btnShowMembers" type="button"><span>👥</span> 关于我们（小组成员）</button>' +
      '<button class="settings-link" id="btnShowFeedback" type="button"><span>💬</span> 提个建议</button>' +
      '</div>' +
      '</div>'
    );

    var choices = dlg.querySelectorAll(".theme-choice");
    choices.forEach(function (b) {
      b.addEventListener("click", function () {
        applyTheme(b.getAttribute("data-theme-id"));
      });
    });
    syncThemeButtons();

    document.getElementById("btnShowGuide").addEventListener("click", openGuide);
    document.getElementById("btnShowAbout").addEventListener("click", openAbout);
    document.getElementById("btnShowMembers").addEventListener("click", openMembers);
    document.getElementById("btnShowFeedback").addEventListener("click", openFeedback);
  }

  function openAbout() {
    openDialog(
      '<div class="settings-head"><h2>关于这个网站</h2>' +
      '<button class="dialog-x" type="button" data-close aria-label="关闭">×</button></div>' +
      '<div class="about-body">' +
      '<div class="about-cat">' + catFace("happy") + '</div>' +
      '<p><strong>AI 模拟面试系统</strong> · v2.0.0</p>' +
      '<p>一个帮大学生练习面试的小工具：选岗位、AI 提问与追问、生成四维能力评分报告。</p>' +
      '<p class="about-note">由四人小组协作完成 · 前端 / 后端 / 题库 / 文档。</p>' +
      '</div>'
    );
  }

  /* ============================================================
     关于我们（小组成员）—— 成员信息在这里填！
     ------------------------------------------------------------
     以后要改成员介绍，只改下面 MEMBERS 这个数组的 name / role / desc 就行，
     想加人就照格式加一条，不用动别的地方。
     ============================================================ */
  var MEMBERS = [
    { name: "李湘湘", role: "组长 · 后端与 AI 内核", desc: "大模型调用、接口、AI 追问、评分、RAG 与语音" },
    { name: "梁楠", role: "知识库与内容", desc: "四岗位 165 道题库、60 篇知识库与校验脚本" },
    { name: "潘林星", role: "前端交互", desc: "页面骨架、对话界面、录音、报告渲染与联调" },
    { name: "张萧丹", role: "工程与文档", desc: "仓库基建、七份项目文档、README 与答辩材料" }
  ];

  function openMembers() {
    var listHtml = MEMBERS.map(function (m) {
      return '<div class="member-card">' +
        '<div class="member-avatar">' + esc(m.name.charAt(0)) + '</div>' +
        '<div class="member-info">' +
        '<div class="member-name">' + esc(m.name) +
        '<span class="member-role">' + esc(m.role) + '</span></div>' +
        '<div class="member-desc">' + esc(m.desc) + '</div>' +
        '</div></div>';
    }).join("");

    openDialog(
      '<div class="settings-head"><h2>关于我们</h2>' +
      '<button class="dialog-x" type="button" data-close aria-label="关闭">×</button></div>' +
      '<div class="members-body">' +
      '<p class="settings-hint">这个项目由我们小组共同创作完成，以下是各自负责的部分：</p>' +
      '<div class="member-list">' + listHtml + '</div>' +
      '<p class="about-note">感谢每一个为此付出的小伙伴 🐾</p>' +
      '</div>'
    );
  }

  /* 简易 HTML 转义（成员名字/介绍里万一有特殊字符也不会破坏结构） */
  function esc(s) {
    return String(s == null ? "" : s)
      .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;").replace(/'/g, "&#39;");
  }

  /* ---------- 提建议：跳转腾讯问卷（真的能收到） ----------
     换问卷时只改下面 FEEDBACK_URL 这一行即可。 */
  var FEEDBACK_URL = "https://wj.qq.com/s2/29049971/6pz6/";

  function openFeedback() {
    var dlg = openDialog(
      '<div class="settings-head"><h2>提个建议</h2>' +
      '<button class="dialog-x" type="button" data-close aria-label="关闭">×</button></div>' +
      '<div class="feedback-body">' +
      '<div class="fb-thanks-cat">' + catFace("happy") + '</div>' +
      '<p class="settings-hint">我们做了一份很短的问卷，花一分钟填一下就好～<br>你的建议会直接送到我们手里，我们会认真看的。</p>' +
      '<div class="fb-actions">' +
      '<button class="btn btn-ghost" id="fbCancel" type="button">先不用了</button>' +
      '<button class="btn btn-primary" id="fbGo" type="button">去填写问卷 →</button>' +
      '</div>' +
      '<p class="fb-note">如果点了没反应，可以直接访问：<a href="' + FEEDBACK_URL + '" target="_blank" rel="noopener">' + FEEDBACK_URL + '</a></p>' +
      '</div>'
    );
    document.getElementById("fbCancel").addEventListener("click", closeDialog);
    document.getElementById("fbGo").addEventListener("click", function () {
      window.open(FEEDBACK_URL, "_blank");
      dlg.querySelector(".feedback-body").innerHTML =
        '<div class="fb-thanks"><div class="fb-thanks-cat">' + catFace("happy") + '</div>' +
        '<h3>问卷已在新窗口打开 🐾</h3>' +
        '<p>填完记得回来呀，谢谢你！</p>' +
        '<button class="btn btn-primary" id="fbDone" type="button">好的</button></div>';
      var done = document.getElementById("fbDone");
      if (done) done.addEventListener("click", closeDialog);
    });
  }

  /* ---------- 右下角齿轮（全站悬浮，统一入口） ---------- */
  var GEAR_SVG =
    '<svg viewBox="0 0 24 24" aria-hidden="true">' +
    '<path fill="currentColor" d="M19.14 12.94a7.6 7.6 0 0 0 .04-.94 7.6 7.6 0 0 0-.04-.94l2.03-1.58a.5.5 0 0 0 .12-.64l-1.92-3.32a.5.5 0 0 0-.6-.22l-2.39.96a7.1 7.1 0 0 0-1.62-.94l-.36-2.54a.5.5 0 0 0-.5-.42h-3.84a.5.5 0 0 0-.5.42l-.36 2.54c-.59.24-1.13.56-1.62.94l-2.39-.96a.5.5 0 0 0-.6.22L2.7 8.84a.5.5 0 0 0 .12.64l2.03 1.58a7.6 7.6 0 0 0 0 1.88l-2.03 1.58a.5.5 0 0 0-.12.64l1.92 3.32c.13.22.39.3.6.22l2.39-.96c.49.38 1.03.7 1.62.94l.36 2.54c.05.24.25.42.5.42h3.84c.25 0 .45-.18.5-.42l.36-2.54c.59-.24 1.13-.56 1.62-.94l2.39.96c.22.08.47 0 .6-.22l1.92-3.32a.5.5 0 0 0-.12-.64l-2.03-1.58zM12 15.5a3.5 3.5 0 1 1 0-7 3.5 3.5 0 0 1 0 7z"/>' +
    '</svg>';

  function ensureGearButton() {
    if (document.getElementById("settingsGear")) return;
    var gear = document.createElement("button");
    gear.className = "settings-gear";
    gear.id = "settingsGear";
    gear.type = "button";
    gear.title = "设置";
    gear.setAttribute("aria-label", "设置");
    gear.innerHTML = GEAR_SVG;
    document.body.appendChild(gear);
  }

  /* ---------- 启动：应用主题 + 首次弹引导 + 绑定齿轮 ---------- */
  function bindSettingsButtons() {
    ensureGearButton();
    var btns = document.querySelectorAll("#settingsGear, #settingsBtn, [data-action='settings']");
    btns.forEach(function (b) {
      b.addEventListener("click", function (e) {
        e.preventDefault();
        openSettings();
      });
    });
  }

  function init() {
    applyTheme(currentTheme());
    bindSettingsButtons();
    /* 首次引导不再自动弹出（那只会让用户一进来就被弹窗打断，
       且个别浏览器会把引导里的小猫误画到页面顶部）。
       需要看说明时，右下角齿轮 -> 使用说明 里随时能打开。 */
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", init);
  } else {
    init();
  }

  return {
    applyTheme: applyTheme,
    openGuide: openGuide,
    openSettings: openSettings,
    openFeedback: openFeedback,
    closeDialog: closeDialog,
    currentTheme: currentTheme
  };
})();
