/* ============================================================
   mock.js —— 假数据层
   ------------------------------------------------------------
   作用：后端还没上线时，让前端整套流程先跑起来。
   所有字段名与 AGENTS.md 第 2 节【逐字一致】，一个都不许改名。

   说明：本项目不使用 ES Module（export / import），
   原因是双击 html 以 file:// 打开时，浏览器会拦截模块加载并报 CORS 错误。
   因此统一用全局对象 window.Mock / window.API 挂载，脚本按顺序引入即可。
   ============================================================ */

window.Mock = (function () {
  "use strict";

  /* ---------------- 岗位列表（契约 2.2 ②） ---------------- */
  var MOCK_POSITIONS = {
    positions: [
      {
        id: "java-backend",
        name: "Java 后端开发",
        description: "面向校招 Java 后端岗位的模拟面试，覆盖集合、并发、JVM 与常用框架。",
        focus: ["Java 基础", "并发与线程池", "JVM", "Spring", "MySQL", "Redis", "系统设计"]
      },
      {
        id: "web-frontend",
        name: "Web 前端开发",
        description: "面向校招 Web 前端岗位的模拟面试，覆盖语言核心、浏览器原理与工程化。",
        focus: ["HTML/CSS", "JavaScript 核心", "浏览器渲染", "网络与缓存", "框架原理", "工程化"]
      },
      {
        id: "qa-test",
        name: "测试开发工程师",
        description: "面向校招测试开发岗位的模拟面试，覆盖用例设计、接口测试与自动化。",
        focus: ["测试基础", "用例设计", "接口测试", "自动化与单元测试", "数据库与SQL", "性能测试", "缺陷与流程"]
      },
      {
        id: "data-dev",
        name: "数据开发工程师",
        description: "面向校招数据开发岗位的模拟面试，覆盖 SQL、数仓与数据处理。",
        focus: ["SQL 与优化", "数据建模", "Python 数据处理", "数仓与ETL", "数据质量", "业务与指标", "大数据基础"]
      }
    ]
  };

  /* ---------------- 当前题目（契约 2.2 ④） ---------------- */
  var MOCK_QUESTION = {
    qid: "JB-T-001",
    question: "HashMap 与 ConcurrentHashMap 的区别？",
    type: "技术知识",
    round: 1,
    is_follow_up: false,
    index: 1,
    total: 8
  };

  /* ------------------------------------------------------------
     作答后的响应序列（契约 2.2 ⑤）
     ------------------------------------------------------------
     设计成"追问 → 追问 → 下一题 → 下一题 → 结束"，
     前端按调用次数依次取，取完最后一环就固定返回 finish。
     ------------------------------------------------------------ */
  var MOCK_ANSWER_RESULTS = [
    /* 第 1 次作答：追问（第 1 轮追问） */
    {
      feedback: "回答抓住了线程安全这个核心，但对扩容机制可以再展开一点。",
      next: "follow_up",
      follow_up_text: "那 ConcurrentHashMap 是怎么保证扩容线程安全的？",
      question: {
        qid: "JB-T-001",
        question: "那 ConcurrentHashMap 是怎么保证扩容线程安全的？",
        type: "技术知识",
        round: 2,
        is_follow_up: true,
        index: 1,
        total: 8
      }
    },

    /* 第 2 次作答：再追问（第 2 轮追问） */
    {
      feedback: "提到了分段锁，但 1.8 之后的实现变化没讲清楚。",
      next: "follow_up",
      follow_up_text: "JDK 1.8 之后为什么放弃了分段锁？",
      question: {
        qid: "JB-T-001",
        question: "JDK 1.8 之后为什么放弃了分段锁？",
        type: "技术知识",
        round: 3,
        is_follow_up: true,
        index: 1,
        total: 8
      }
    },

    /* 第 3 次作答：换下一题 */
    {
      feedback: "这题理解到位了，我们看下一题。",
      next: "next_question",
      follow_up_text: null,
      question: {
        qid: "JB-T-002",
        question: "线程池的核心参数有哪些？分别起什么作用？",
        type: "技术知识",
        round: 1,
        is_follow_up: false,
        index: 2,
        total: 8
      }
    },

    /* 第 4 次作答：换下一题 */
    {
      feedback: "参数说全了，但拒绝策略的实际取舍可以再具体些。",
      next: "next_question",
      follow_up_text: null,
      question: {
        qid: "JB-T-003",
        question: "说说 JVM 的内存区域划分，哪些区域会 OOM？",
        type: "技术知识",
        round: 1,
        is_follow_up: false,
        index: 3,
        total: 8
      }
    },

    /* 第 5 次作答：面试结束 */
    {
      feedback: "整场表现不错，节奏和表达都稳。",
      next: "finish",
      follow_up_text: null,
      question: null
    }
  ];

  /* ---------------- 评分报告（契约 2.2 ⑦⑧） ---------------- */
  var MOCK_REPORT = {
    session_id: "mock-session-001",
    position_id: "java-backend",
    position_name: "Java 后端开发",
    duration_seconds: 620,
    answered_count: 7,
    total_count: 8,
    scores: {
      correctness: 3.5,
      depth: 3.0,
      logic: 4.0,
      match: 3.5
    },
    overall: 3.5,
    highlights: [
      "回答缓存穿透时主动提到布隆过滤器，思路清晰",
      "讲线程池参数时能结合实际项目举例，可信度高"
    ],
    weaknesses: [
      "对 ThreadLocal 的内存泄漏风险没有展开",
      "JVM 调优缺少具体参数与实测数据支撑"
    ],
    suggestions: [
      "整理一份 JVM 调优的实战案例，用具体参数说明调整前后差异",
      "把并发容器的演进过程串成一条线，答辩时更容易讲透"
    ],
    references: [
      { title: "Redis 缓存设计", file: "knowledge_base/java-backend/redis_cache.md" },
      { title: "并发容器与线程安全", file: "knowledge_base/java-backend/concurrent_collection.md" }
    ],
    qa_history: [
      {
        qid: "JB-T-001",
        question: "HashMap 与 ConcurrentHashMap 的区别？",
        answer: "ConcurrentHashMap 是线程安全的，HashMap 不是。前者通过 CAS 和 synchronized 保证并发安全。",
        follow_ups: [
          {
            question: "那 ConcurrentHashMap 是怎么保证扩容线程安全的？",
            answer: "扩容时通过 ForwardingNode 标记迁移中的桶，读操作遇到它会转到新表继续查；写操作帮忙一起迁移，用 synchronized 锁住单个桶，配合 CAS 保证同一时刻只有一个线程迁移该桶。"
          },
          {
            question: "JDK 1.8 之后为什么放弃了分段锁？",
            answer: "分段锁把整个表切成固定几段，并发度被段数限制。1.8 改成对每个桶（链表头节点）单独加锁，锁粒度更细，并发度随桶数提升，并用 CAS 处理无冲突的插入。"
          }
        ],
        abandoned: false
      },
      {
        qid: "JB-T-002",
        question: "线程池的核心参数有哪些？分别起什么作用？",
        answer: "核心线程数、最大线程数、空闲存活时间、时间单位、任务队列、线程工厂、拒绝策略。",
        follow_ups: [],
        abandoned: false
      },
      {
        qid: "JB-T-008",
        question: "如果让你设计一个短链接服务，你会怎么考虑？",
        answer: "不知道。",
        follow_ups: [],
        abandoned: true
      }
    ],
    status: "done"
  };

  /* 空报告：用于验证「一题未答」时的空态。
     status = empty，数组字段仍返回 []，绝不返回 null */
  var MOCK_REPORT_EMPTY = {
    session_id: "mock-session-empty",
    position_id: "java-backend",
    position_name: "Java 后端开发",
    duration_seconds: 35,
    answered_count: 0,
    total_count: 8,
    scores: {
      correctness: null,
      depth: null,
      logic: null,
      match: null
    },
    overall: null,
    highlights: [],
    weaknesses: [],
    suggestions: [],
    references: [],
    qa_history: [],
    status: "empty"
  };

  /* ------------------------------------------------------------
     内部计数器：模拟后端"每次调用往下走一格"
     ------------------------------------------------------------ */
  var answerCursor = 0;

  function nextAnswerResult() {
    if (answerCursor < MOCK_ANSWER_RESULTS.length) {
      var item = MOCK_ANSWER_RESULTS[answerCursor];
      answerCursor += 1;
      return item;
    }
    /* 超出序列后固定返回 finish，避免越界 */
    return {
      feedback: "面试已结束。",
      next: "finish",
      follow_up_text: null,
      question: null
    };
  }

  /* 重置进度：刷新页面或重新开始时调用 */
  function resetCursor() {
    answerCursor = 0;
  }

  /* ============================================================
     第二版新增假数据：历史记录列表 / 简历匹配
     （后端接口下午才上线，先用假数据把页面画通）
     ============================================================ */
  var MOCK_SESSIONS = {
    total: 4,
    sessions: [
      {
        session_id: "316bdbdc", position_id: "java-backend",
        position_name: "Java 后端开发", created_at: "2026-12-13T14:03:51",
        duration_seconds: 245, status: "done",
        answered_count: 8, total_count: 8, overall: 3.4
      },
      {
        session_id: "a1b2c3d4", position_id: "web-frontend",
        position_name: "Web 前端开发", created_at: "2026-12-12T20:15:30",
        duration_seconds: 430, status: "partial",
        answered_count: 5, total_count: 8, overall: 2.8
      },
      {
        session_id: "e5f6g7h8", position_id: "java-backend",
        position_name: "Java 后端开发", created_at: "2026-12-11T09:42:10",
        duration_seconds: 120, status: "empty",
        answered_count: 0, total_count: 8, overall: null
      },
      {
        session_id: "i9j0k1l2", position_id: "web-frontend",
        position_name: "Web 前端开发", created_at: "2026-12-10T16:20:00",
        duration_seconds: 310, status: "done",
        answered_count: 8, total_count: 8, overall: 4.1
      }
    ]
  };

  var MOCK_MATCH = {
    recommended: "java-backend",
    position_name: "Java 后端开发",
    reason: "提到 Spring Boot、MySQL 和接口开发经验，与后端岗位匹配",
    confidence: 0.86,
    alternatives: [
      {
        position_id: "web-frontend", position_name: "Web 前端开发",
        reason: "也提到了一些页面开发经历，可以作为备选"
      }
    ]
  };

  /* ---------------- 简历匹配（按内容判断，避免乱打也推荐） ----------------
     规则：简历里出现任一技术关键词才推荐对应岗位；全是乱打的数字/文字
     则 matched=false、"暂无合适的岗位"。字段与契约一致。 */
  var MATCH_RULES = [
    {
      id: "java-backend", name: "Java 后端开发",
      words: ["java", "spring", "springboot", "mybatis", "mysql", "redis", "jvm", "后端", "微服务", "dubbo", "kafka", "线程池", "并发"]
    },
    {
      id: "web-frontend", name: "Web 前端开发",
      words: ["前端", "javascript", "typescript", "vue", "react", "angular", "html", "css", "浏览器", "webpack", "vite", "node", "dom", "页面"]
    },
    {
      id: "qa-test", name: "测试开发工程师",
      words: ["测试", "qa", "自动化测试", "测试用例", "selenium", "pytest", "jmeter", "接口测试", "性能测试", "缺陷", "质量"]
    },
    {
      id: "data-dev", name: "数据开发工程师",
      words: ["数据", "etl", "hadoop", "spark", "hive", "数据仓库", "数仓", "sql", "flink", "大数据", "数据管道"]
    }
  ];

  function matchResumeSmart(resumeText) {
    var text = String(resumeText || "").toLowerCase();
    var hits = [];
    MATCH_RULES.forEach(function (rule) {
      var score = 0;
      rule.words.forEach(function (w) {
        if (text.indexOf(w) !== -1) { score += 1; }
      });
      if (score > 0) { hits.push({ rule: rule, score: score }); }
    });

    /* 一个技术词都没命中：暂无合适的岗位，不推荐任何岗位 */
    if (hits.length === 0) {
      return {
        matched: false,
        recommended: "",
        position_name: "",
        reason: "简历中没有检测到与目标岗位相关的技术经历或关键词",
        confidence: 0.1,
        alternatives: []
      };
    }

    hits.sort(function (a, b) { return b.score - a.score; });
    var top = hits[0];
    var alts = hits.slice(1, 3).map(function (h) {
      return {
        position_id: h.rule.id,
        position_name: h.rule.name,
        reason: "简历中也提到了一些相关经历，可以作为备选"
      };
    });

    return {
      matched: true,
      recommended: top.rule.id,
      position_name: top.rule.name,
      reason: "简历中检测到与" + top.rule.name + "相关的技术经历与关键词",
      confidence: Math.min(0.9, 0.55 + top.score * 0.06),
      alternatives: alts
    };
  }

  /* 提供一个统一出口，api.js 只认这里 */
  return {
    MOCK_POSITIONS: MOCK_POSITIONS,
    MOCK_QUESTION: MOCK_QUESTION,
    MOCK_ANSWER_RESULTS: MOCK_ANSWER_RESULTS,
    MOCK_REPORT: MOCK_REPORT,
    MOCK_REPORT_EMPTY: MOCK_REPORT_EMPTY,
    MOCK_SESSIONS: MOCK_SESSIONS,
    MOCK_MATCH: MOCK_MATCH,
    matchResumeSmart: matchResumeSmart,
    nextAnswerResult: nextAnswerResult,
    resetCursor: resetCursor
  };
})();
