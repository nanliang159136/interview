package com.group.aiinterviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.group.aiinterviewer.model.AnswerRecord;
import com.group.aiinterviewer.model.FollowUpItem;
import com.group.aiinterviewer.model.QaHistoryItem;
import com.group.aiinterviewer.model.Report;
import com.group.aiinterviewer.model.ReportScores;
import com.group.aiinterviewer.model.Session;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 报告"服务端二次校验"的单元测试（<b>不启动容器、不调模型、不花钱</b>）。
 *
 * <p>解决的问题：报告是评委最容易当场挑刺的地方（"你这项分怎么来的""这条亮点我说过吗"）。
 * 而模型的输出不可控 —— 会缺键、会给 5.3、会写 "3.5 分"、会编造学生没说过的话。
 * 所以这些"防抽风"的修正逻辑必须逐条测到，而不是靠手点接口碰运气。</p>
 *
 * <p>{@code normalizeReport(...)} 是本类唯一被测目标：它只做"模型 JSON → 合法报告"的转换，
 * 不碰网络，所以可以传任意脏数据进来测。</p>
 */
class ScoringServiceTest {

    private ScoringService scoringService;
    private QuestionBankService questionBankService;

    /**
     * 构造一套真实依赖（题库走 classpath 兜底，不会受 B 的题库影响）。
     *
     * <p>知识库指向一个不存在的临时目录：本类测的是"模型输出 → 合法报告"的二次校验，
     * 检索恒为空、{@code referenceExists} 恒为 false，这样原有的 18 个断言一个字都不用改
     * （{@code references} 本来就该是 []）。</p>
     */
    @BeforeEach
    void setUp() {
        questionBankService = new QuestionBankService("./data-dir-must-not-exist");
        PositionService positionService = new PositionService();
        LlmService llmService = new LlmService("", "https://api.deepseek.com", "deepseek-chat");
        RagService ragService = new RagService("./knowledge-base-must-not-exist");
        scoringService = new ScoringService(llmService, positionService, questionBankService, ragService, 8);
    }

    // ==========================================================
    // 分数：补缺 / 截断 / 脏字符串 / 重算
    // ==========================================================

    @Test
    @DisplayName("scores 缺键 → 补 3.0，overall 由服务端按四项平均重算")
    void missingKeysAreFilledWithThree() {
        String modelRaw = "{\"scores\":{\"correctness\":4.5,\"depth\":4.0}}";
        Report report = normalize(sessionWithTwoAnswers(), modelRaw, false);

        assertEquals(4.5, report.scores().correctness());
        assertEquals(4.0, report.scores().depth());
        assertEquals(3.0, report.scores().logic(), "缺键必须补 3.0");
        assertEquals(3.0, report.scores().match(), "缺键必须补 3.0");
        // (4.5 + 4.0 + 3.0 + 3.0) / 4 = 3.625 → 一位小数 3.6
        assertEquals(3.6, report.overall());
    }

    @Test
    @DisplayName("分数越界 → 截断到 [1.0, 5.0]")
    void outOfRangeScoresAreClamped() {
        String modelRaw = "{\"scores\":{\"correctness\":8.0,\"depth\":0.2,\"logic\":3.0,\"match\":5.0}}";
        Report report = normalize(sessionWithTwoAnswers(), modelRaw, false);

        assertEquals(5.0, report.scores().correctness());
        assertEquals(1.0, report.scores().depth());
        assertEquals(3.0, report.scores().logic());
        assertEquals(5.0, report.scores().match());
        assertEquals(3.5, report.overall());   // (5.0+1.0+3.0+5.0)/4 = 3.5
    }

    @Test
    @DisplayName("分数是脏字符串（\"3.5 分\"）→ 抠出数字；抠不出来补 3.0")
    void messyStringScoresAreParsed() {
        String modelRaw = "{\"scores\":{\"correctness\":\"3.5 分\",\"depth\":\"2/5\",\"logic\":\"还行\",\"match\":\"4\"}}";
        Report report = normalize(sessionWithTwoAnswers(), modelRaw, false);

        assertEquals(3.5, report.scores().correctness());
        assertEquals(2.0, report.scores().depth());
        assertEquals(3.0, report.scores().logic(), "抠不出数字必须补 3.0");
        assertEquals(4.0, report.scores().match());
    }

    @Test
    @DisplayName("模型自己给的 overall 一律不采信，必须重算")
    void overallIsAlwaysRecomputed() {
        String modelRaw = "{\"scores\":{\"correctness\":4.0,\"depth\":4.0,\"logic\":4.0,\"match\":4.0},\"overall\":9.9}";
        Report report = normalize(sessionWithTwoAnswers(), modelRaw, false);

        assertEquals(4.0, report.overall(), "overall 必须等于四项平均，而不是模型给的值");
    }

    @Test
    @DisplayName("scores 不是对象 → 整块按规则重算（四项都在合法区间）")
    void nonObjectScoresFallBackToRules() {
        Report report = normalize(sessionWithTwoAnswers(), "{\"scores\":\"我不会打分\"}", false);

        assertNotNull(report.scores());
        assertScoreInRange(report.scores().correctness());
        assertScoreInRange(report.scores().depth());
        assertScoreInRange(report.scores().logic());
        assertScoreInRange(report.scores().match());
        assertNotNull(report.overall());
    }

    // ==========================================================
    // 数组：null / 非数组 / 非字符串元素
    // ==========================================================

    @Test
    @DisplayName("数组字段是 null → 转成 []，绝不能返回 null")
    void nullArraysBecomeEmptyLists() {
        String modelRaw = "{\"scores\":{\"correctness\":3.0,\"depth\":3.0,\"logic\":3.0,\"match\":3.0},"
                + "\"highlights\":null,\"weaknesses\":null,\"suggestions\":null,\"references\":null}";
        Report report = normalize(sessionWithTwoAnswers(), modelRaw, false);

        assertNotNull(report.highlights());
        assertNotNull(report.weaknesses());
        assertNotNull(report.suggestions());
        assertNotNull(report.references());
        assertNotNull(report.qaHistory());
        assertFalse(report.highlights().isEmpty(), "亮点被清空后必须用规则版补上至少一条");
    }

    @Test
    @DisplayName("数组里的非字符串元素 → 过滤掉，不进响应")
    void nonStringArrayElementsAreDropped() {
        String modelRaw = "{\"scores\":{\"correctness\":3.0,\"depth\":3.0,\"logic\":3.0,\"match\":3.0},"
                + "\"weaknesses\":[123,{\"a\":1},\"「JVM 的内存区域是怎么划分的？」这题你选择了跳过，真实面试里通常会被继续追问。\"]}";
        Report report = normalize(sessionWithTwoAnswers(), modelRaw, false);

        assertEquals(1, report.weaknesses().size());
        assertTrue(report.weaknesses().get(0).contains("跳过"));
    }

    // ==========================================================
    // 亮点证据校验（评委最可能当场验证的点）
    // ==========================================================

    @Test
    @DisplayName("亮点必须能在学生回答里找到 ≥6 字原文，编造的一条会被丢弃")
    void fabricateHighlightIsDropped() {
        String modelRaw = "{\"scores\":{\"correctness\":3.5,\"depth\":3.0,\"logic\":4.0,\"match\":3.5},"
                + "\"highlights\":[\"你提到 ConcurrentHashMap 是线程安全的，这点是对的\","
                + "\"你对 Redis 缓存穿透的解答很到位\"]}";
        Report report = normalize(sessionWithTwoAnswers(), modelRaw, false);

        assertTrue(report.highlights().stream().noneMatch(h -> h.contains("Redis")),
                "学生根本没提过 Redis，这条亮点必须被丢弃");
        assertTrue(report.highlights().stream().anyMatch(h -> h.contains("ConcurrentHashMap")),
                "有原文支撑的亮点必须保留");
    }

    // ==========================================================
    // empty / partial 场景
    // ==========================================================

    @Test
    @DisplayName("scores 序列化后必须正好四个键（防止多余 getter 混进响应）")
    void scoresSerializeWithExactlyFourKeys() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        String json = mapper.writeValueAsString(new ReportScores(3.5, 3.0, 4.0, 3.5));
        java.util.List<String> keys = new java.util.ArrayList<>();
        mapper.readTree(json).fieldNames().forEachRemaining(keys::add);

        assertEquals(List.of("correctness", "depth", "logic", "match"), keys,
                "scores 只能有四个键，多一个都算违约（实测曾因为 isAllNull() 多出 allNull）");
    }

    @Test
    @DisplayName("一题未答 → status=empty，四项分数与 overall 全为 null，highlights 非空")
    void emptyReportWhenNothingAnswered() {
        Session session = newSession();
        Report report = scoringService.normalizeReport(session, "Java 后端开发",
                List.of(), 65, null, false);

        assertEquals(Report.STATUS_EMPTY, report.status());
        assertEquals(0, report.answeredCount());
        assertEquals(8, report.totalCount());
        assertTrue(report.scores().hasNoScore(), "empty 场景四项必须全为 null");
        assertNull(report.overall());
        assertFalse(report.highlights().isEmpty());
        assertTrue(report.highlights().get(0).contains("本次未完成作答"));
        assertTrue(report.qaHistory().isEmpty());
    }

    @Test
    @DisplayName("有题被放弃 → status=partial；answered_count 按 qa_history 重算")
    void partialStatusWhenAnyAbandoned() {
        Report report = normalize(sessionWithTwoAnswers(), "{\"scores\":{\"correctness\":3.0}}", false);

        assertEquals(Report.STATUS_PARTIAL, report.status());
        assertEquals(2, report.answeredCount());
        assertEquals(report.qaHistory().size(), report.answeredCount());
    }

    @Test
    @DisplayName("没有放弃的题 → status=done")
    void doneStatusWithoutAbandoned() {
        Session session = newSession();
        session.getAnswers().add(new AnswerRecord("JB-T-001", "HashMap 与 ConcurrentHashMap 的区别？",
                "ConcurrentHashMap 通过 CAS 和桶级 synchronized 保证线程安全，扩容时多线程协助迁移", 1));

        Report report = scoringService.normalizeReport(session, "Java 后端开发",
                scoringService.buildQaHistory(session), 120, "{\"scores\":{\"correctness\":4.0}}", false);

        assertEquals(Report.STATUS_DONE, report.status());
        assertEquals(1, report.answeredCount());
    }

    // ==========================================================
    // 降级路径 & 引用过滤
    // ==========================================================

    @Test
    @DisplayName("降级：完全不传模型输出 → 四维分数由规则算出，建议末尾有降级说明")
    void degradedReportHasRuleScoresAndNotice() {
        Report report = normalize(sessionWithTwoAnswers(), null, true);

        assertNotNull(report.scores());
        assertScoreInRange(report.scores().correctness());
        assertScoreInRange(report.scores().depth());
        assertScoreInRange(report.scores().logic());
        assertScoreInRange(report.scores().match());
        assertNotNull(report.overall());
        String lastSuggestion = report.suggestions().get(report.suggestions().size() - 1);
        assertTrue(lastSuggestion.contains("本次为快速评估"), "降级时最后一条建议必须是固定说明");
        assertTrue(report.suggestions().size() <= 3);
    }

    @Test
    @DisplayName("降级：模型输出不是 JSON（比如纯文本）→ 自动降级为规则评估，不抛异常")
    void garbageModelOutputDegradesInsteadOfThrowing() {
        Report report = normalize(sessionWithTwoAnswers(), "抱歉，我无法完成这个任务。", false);

        assertNotNull(report.scores());
        assertNotNull(report.overall());
        assertTrue(report.overall() >= 1.0 && report.overall() <= 5.0, "降级后 overall 仍必须是合法分数");
        assertTrue(report.suggestions().stream().anyMatch(s -> s.contains("本次为快速评估")),
                "解析失败也属于降级，必须带降级说明");
    }

    @Test
    @DisplayName("references 只保留知识库里真实存在的文件（当前无知识库 → 一律 []）")
    void referencesAreFilteredToExistingFiles() {
        String modelRaw = "{\"scores\":{\"correctness\":3.0},"
                + "\"references\":[{\"title\":\"Redis 缓存设计\",\"file\":\"knowledge_base/java-backend/redis_cache.md\"},"
                + "{\"title\":\"瞎编的\",\"file\":\"../../etc/passwd\"}]}";
        Report report = normalize(sessionWithTwoAnswers(), modelRaw, false);

        assertNotNull(report.references());
        assertTrue(report.references().isEmpty(), "不存在的文件与越界路径都必须被过滤掉");
    }

    @Test
    @DisplayName("duration_seconds 由传入值决定；total_count 固定 8")
    void durationAndTotalCountAreFixed() {
        Report report = scoringService.normalizeReport(sessionWithTwoAnswers(), "Java 后端开发",
                scoringService.buildQaHistory(sessionWithTwoAnswers()), 620, "{\"scores\":{\"correctness\":3.0}}", false);

        assertEquals(620, report.durationSeconds());
        assertEquals(8, report.totalCount());
        assertEquals("java-backend", report.positionId());
        assertEquals("Java 后端开发", report.positionName());
        assertEquals("test0002", report.sessionId());
    }

    @Test
    @DisplayName("qa_history 聚合：answer 只放原题回答，追问与追问回答成对进 follow_ups（对象数组）")
    void buildQaHistoryPairsEachFollowUpWithItsAnswer() {
        Session session = newSession();
        AnswerRecord round1 = new AnswerRecord("JB-T-001", "HashMap 与 ConcurrentHashMap 的区别？",
                "第一轮回答：线程安全", 1);
        round1.getFollowUps().add("它靠什么保证线程安全？");
        AnswerRecord round2 = new AnswerRecord("JB-T-001", "HashMap 与 ConcurrentHashMap 的区别？",
                "第二轮回答：CAS 加 synchronized", 2);
        round2.getFollowUps().add("扩容的时候呢？");
        AnswerRecord round3 = new AnswerRecord("JB-T-001", "HashMap 与 ConcurrentHashMap 的区别？",
                "第三轮回答：分段迁移", 3);
        session.getAnswers().addAll(List.of(round1, round2, round3));

        List<QaHistoryItem> qa = scoringService.buildQaHistory(session);

        assertEquals(1, qa.size());
        QaHistoryItem item = qa.get(0);
        assertEquals("第一轮回答：线程安全", item.answer(), "外层 answer 只放学生对原题的回答");
        assertEquals(List.of(
                new FollowUpItem("它靠什么保证线程安全？", "第二轮回答：CAS 加 synchronized"),
                new FollowUpItem("扩容的时候呢？", "第三轮回答：分段迁移")), item.followUps());
        assertEquals("第一轮回答：线程安全\n第二轮回答：CAS 加 synchronized\n第三轮回答：分段迁移",
                item.fullAnswerText(), "内部打分仍要看到全部轮次的回答");
    }

    @Test
    @DisplayName("qa_history 聚合：追问没来得及回答时保留问题，answer 为空串")
    void buildQaHistoryKeepsUnansweredFollowUp() {
        Session session = newSession();
        AnswerRecord round1 = new AnswerRecord("JB-T-001", "HashMap 与 ConcurrentHashMap 的区别？",
                "只答了原题就结束了", 1);
        round1.getFollowUps().add("还没回答的追问");
        session.getAnswers().add(round1);

        QaHistoryItem item = scoringService.buildQaHistory(session).get(0);

        assertEquals(List.of(new FollowUpItem("还没回答的追问", "")), item.followUps());
        assertEquals("只答了原题就结束了", item.fullAnswerText());
    }

    @Test
    @DisplayName("qa_history 序列化：follow_ups 是 {question, answer} 对象数组，不多出内部字段")
    void qaHistoryFollowUpsSerializeAsObjects() throws Exception {
        Session session = newSession();
        AnswerRecord round1 = new AnswerRecord("JB-T-001", "HashMap 与 ConcurrentHashMap 的区别？", "首轮回答", 1);
        round1.getFollowUps().add("追问的问题");
        AnswerRecord round2 = new AnswerRecord("JB-T-001", "HashMap 与 ConcurrentHashMap 的区别？", "追问的回答", 2);
        session.getAnswers().addAll(List.of(round1, round2));

        com.fasterxml.jackson.databind.ObjectMapper mapper =
                new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.JsonNode root = mapper.readTree(
                mapper.writeValueAsString(scoringService.buildQaHistory(session))).get(0);

        com.fasterxml.jackson.databind.JsonNode followUps = root.get("follow_ups");
        assertTrue(followUps.isArray());
        assertEquals("追问的问题", followUps.get(0).get("question").asText());
        assertEquals("追问的回答", followUps.get(0).get("answer").asText());
        assertEquals("首轮回答", root.get("answer").asText());
        assertFalse(root.has("full_answer_text"), "fullAnswerText 只给内部用，不能出现在响应里");
    }

    // ==========================================================
    // 降级文案：不能与分数自相矛盾、不能整段同句式
    // ==========================================================

    @Test
    @DisplayName("答非所问的降级报告：亮点不写批评（不出现\"不是同一个方向\"），不足里写清漏掉的要点")
    void offTopicAnswerNeverAppearsInHighlights() {
        Session session = newSession();
        session.getAnswers().add(new AnswerRecord("JB-P-001",
                "挑一个你做过的最有技术含量的项目，讲讲你负责的部分和遇到的最大困难。",
                "我觉得主要看场景，首先 ConcurrentHashMap 是线程安全的，它用 CAS 加 synchronized 保证并发安全，读操作不加锁所以性能更好", 1));

        Report report = normalize(session, "模型不可用", true);

        assertEquals(1.5, report.scores().correctness(), "这条回答一条要点都没命中，correctness 必须是 1.5");
        String allHighlights = String.join(" | ", report.highlights());
        assertFalse(allHighlights.contains("不是同一个方向"),
                "“不是同一个方向”是批评，不能出现在亮点栏，实际=" + allHighlights);
        assertFalse(allHighlights.contains("方向是对的"), "更不能写\"方向是对的\"");
        assertTrue(allHighlights.contains("完成了本场面试的作答"),
                "整场都没命中要点时，亮点只给中性的完成说明，实际=" + allHighlights);

        String allWeaknesses = String.join(" | ", report.weaknesses());
        assertTrue(allWeaknesses.contains("项目背景与规模"),
                "漏掉的要点应该在不足栏里写清，实际=" + allWeaknesses);
    }

    @Test
    @DisplayName("报告 JSON 格式坏 → 自动重试一次模型，第二次合法则采用模型结果、不降级")
    void retriesOnceWhenReportJsonIsBroken() {
        int[] calls = {0};
        LlmService stub = new LlmService("", "https://example.invalid", "qwen-plus") {
            @Override
            public String chatForReport(String system, String user) {
                calls[0]++;
                if (calls[0] == 1) {
                    return "{\"scores\": {\"correctness\": 4.2, broken";
                }
                return "{\"scores\":{\"correctness\":4.2,\"depth\":4.0,\"logic\":4.0,\"match\":4.0},"
                        + "\"highlights\":[\"能说出线程安全的做法\"],\"weaknesses\":[\"边界条件说得少\"],"
                        + "\"suggestions\":[\"补充边界场景的说明\"],\"references\":[]}";
            }
        };
        ScoringService retryService = new ScoringService(stub, new PositionService(), questionBankService,
                new RagService("./knowledge-base-must-not-exist"), 8);

        Report report = retryService.generate(sessionWithTwoAnswers());

        assertEquals(2, calls[0], "第一次 JSON 坏了应该只重试一次");
        assertEquals(4.2, report.scores().correctness(), "重试成功后应采用模型返回的分数");
        assertTrue(report.suggestions().stream().anyMatch(x -> x.contains("补充边界场景的说明")),
                "重试成功后应使用模型建议，实际=" + report.suggestions());
        assertFalse(report.suggestions().stream().anyMatch(x -> x.contains("快速评估")),
                "重试成功就不应再是降级报告");
    }

    @Test
    @DisplayName("报告 JSON 两次都坏 → 最多重试一次，仍降级为规则评估并带降级说明")
    void fallsBackAfterSingleRetryWhenJsonStillBroken() {
        int[] calls = {0};
        LlmService stub = new LlmService("", "https://example.invalid", "qwen-plus") {
            @Override
            public String chatForReport(String system, String user) {
                calls[0]++;
                return "抱歉，这次不是 JSON。";
            }
        };
        ScoringService retryService = new ScoringService(stub, new PositionService(), questionBankService,
                new RagService("./knowledge-base-must-not-exist"), 8);

        Report report = retryService.generate(sessionWithTwoAnswers());

        assertEquals(2, calls[0], "最多重试一次，不能无限调模型");
        assertNotNull(report.scores());
        assertTrue(report.suggestions().stream().anyMatch(x -> x.contains("本次为快速评估")),
                "重试后仍坏必须降级并带说明，实际=" + report.suggestions());
    }

    @Test
    @DisplayName("降级建议的 2 条不能是同一句式（否则像模板机器批量生成）")
    void degradedSuggestionsRotatePatterns() {
        Session session = newSession();
        session.getAnswers().add(new AnswerRecord("JB-P-001",
                "挑一个你做过的最有技术含量的项目，讲讲你负责的部分和遇到的最大困难。",
                "我觉得主要看场景，先看 ConcurrentHashMap 的线程安全实现，它用 CAS 加 synchronized 保证并发安全", 1));
        session.getAnswers().add(new AnswerRecord("JB-B-001",
                "讲一次你和同学在项目里意见不一致的经历，最后是怎么解决的？",
                "我觉得主要看场景，先看 ConcurrentHashMap 的线程安全实现，它用 CAS 加 synchronized 保证并发安全", 1));

        Report report = normalize(session, "模型不可用", true);
        List<String> suggestions = report.suggestions();

        assertEquals(3, suggestions.size(), "2 条规则建议 + 1 条降级说明");
        assertTrue(suggestions.get(0).contains("准备成能讲 30 秒"), "第 1 条用句式一，实际=" + suggestions.get(0));
        assertTrue(suggestions.get(1).contains("用一道你熟悉的场景"), "第 2 条必须换成句式二，实际=" + suggestions.get(1));
        assertTrue(suggestions.get(2).contains("快速评估"), "最后一条必须是固定的降级说明，实际=" + suggestions.get(2));
    }

    @Test
    @DisplayName("降级规则版 depth = 字数分 × 0.5 + 正确性分 × 0.5：写得长但答错不再拿到高深度分")
    void ruleDepthIsHalfLengthHalfCorrectness() {
        // 38 字、四条要点全中：字数分 2.2、正确性 4.8 → depth = 3.5（旧算法只看字数会封顶在 2.2）
        Session shortButRight = newSession();
        shortButRight.getAnswers().add(new AnswerRecord("JB-T-001", "HashMap 与 ConcurrentHashMap 的区别？",
                "线程安全，CAS 与 synchronized，扩容机制，使用场景都考虑到了", 1));
        ReportScores shortScores = scoringService.computeRuleScores("java-backend",
                scoringService.buildQaHistory(shortButRight));
        assertEquals(4.8, shortScores.correctness());
        assertEquals(3.5, shortScores.depth(), "短但对：0.5×2.2 + 0.5×4.8 = 3.5");

        // 255 字但与题目无关：字数分 4.5、正确性 1.5 → depth = 3.0（旧算法会盲给 4.5）
        Session longButWrong = newSession();
        longButWrong.getAnswers().add(new AnswerRecord("JB-T-001", "HashMap 与 ConcurrentHashMap 的区别？",
                "今天天气很好我们一起去吃饭然后散步".repeat(15), 1));
        ReportScores longScores = scoringService.computeRuleScores("java-backend",
                scoringService.buildQaHistory(longButWrong));
        assertEquals(1.5, longScores.correctness());
        assertEquals(3.0, longScores.depth(), "长但错：0.5×4.5 + 0.5×1.5 = 3.0，不能靠注水拿到 4.5");
    }

    @Test
    @DisplayName("规则要命中：整句 key_points 换种说法也能命中，跑题回答不命中；旧关键词写法照旧")
    void keyPointHitSupportsFullSentenceKeyPoints() {
        String keyPoint = "复合索引必须从最左列开始匹配才能用";
        assertTrue(ScoringService.keyPointHit("查询条件必须从最左列开始匹配，否则复合索引用不上", keyPoint),
                "换了一种说法的回答应命中整句要点");
        assertFalse(ScoringService.keyPointHit("索引失效可能是因为发生了数据类型转换", keyPoint),
                "与要点无关的回答不能命中");
        assertTrue(ScoringService.keyPointHit("ConcurrentHashMap 是线程安全的", "线程安全"),
                "旧的关键词写法（2 字词）仍需命中");
    }

    // ==========================================================
    // 测试辅助
    // ==========================================================

    /**
     * 调被测方法（顺手把 qa_history 也构出来，避免每个用例重复三行）。
     *
     * @param session  会话
     * @param modelRaw 模型原始输出
     * @param degraded 是否降级
     * @return 报告
     */
    private Report normalize(Session session, String modelRaw, boolean degraded) {
        List<QaHistoryItem> qaHistory = scoringService.buildQaHistory(session);
        return scoringService.normalizeReport(session, "Java 后端开发", qaHistory, 300, modelRaw, degraded);
    }

    /**
     * 造一个"答了 2 题、其中 1 题放弃"的 java-backend 会话。
     *
     * @return 会话
     */
    private Session sessionWithTwoAnswers() {
        Session session = newSession();
        AnswerRecord first = new AnswerRecord("JB-T-001", "HashMap 与 ConcurrentHashMap 的区别？",
                "ConcurrentHashMap 是线程安全的，它用 CAS 加 synchronized 保证线程安全，读操作不加锁所以并发读性能更好", 1);
        AnswerRecord second = new AnswerRecord("JB-T-002", "JVM 的内存区域是怎么划分的？", "不知道", 1);
        second.setAbandoned(true);
        session.getAnswers().add(first);
        session.getAnswers().add(second);
        return session;
    }

    /**
     * @return 一个 java-backend 的空会话
     */
    private Session newSession() {
        Session session = new Session();
        session.setId("test0002");
        session.setPositionId("java-backend");
        session.setCreatedAt(System.currentTimeMillis() - 60_000);
        return session;
    }

    /**
     * 断言分数在 [1.0, 5.0] 且只有一位小数。
     *
     * @param value 分数
     */
    private void assertScoreInRange(Double value) {
        assertNotNull(value);
        assertTrue(value >= 1.0 && value <= 5.0, "分数必须在 1.0~5.0，实际=" + value);
        assertEquals(0.0, Math.abs(value * 10 - Math.round(value * 10)), 1e-9, "分数必须只有一位小数");
    }

    // ==========================================================
    // 题目编号替换：报告文案里不许出现 JB-P-008 这种内部 ID
    // ==========================================================

    @Test
    @DisplayName("文案里的题目编号被换成「第 N 题」")
    void replaceQidWithQuestionOrder() {
        List<QaHistoryItem> qaHistory = List.of(
                new QaHistoryItem("JB-T-001", "说说 HashMap 的底层结构", "回答一", List.of(), false),
                new QaHistoryItem("JB-P-008", "你们项目写单元测试吗", "回答二", List.of(), false));

        List<String> cleaned = scoringService.replaceQids(
                List.of("JB-P-008 未回答联合索引的具体字段和顺序"), qaHistory);

        assertEquals(1, cleaned.size());
        assertEquals("第 2 题 未回答联合索引的具体字段和顺序", cleaned.get(0));
    }

    @Test
    @DisplayName("编号紧贴中文也能替换（Java 的 \\b 在这里不成立）")
    void replaceQidDirectlyAfterChinese() {
        List<QaHistoryItem> qaHistory = List.of(
                new QaHistoryItem("JB-T-001", "第一题", "回答一", List.of(), false),
                new QaHistoryItem("JB-T-002", "第二题", "回答二", List.of(), false),
                new QaHistoryItem("JB-P-003", "第三题", "回答三", List.of(), false));

        List<String> cleaned = scoringService.replaceQids(
                List.of("针对JB-P-003，模拟一次压测观察耗时"), qaHistory);

        assertEquals("针对第 3 题，模拟一次压测观察耗时", cleaned.get(0));
    }

    @Test
    @DisplayName("模型编造的编号（不在本场记录里）换成「这道题」")
    void replaceUnknownQidWithGenericText() {
        List<QaHistoryItem> qaHistory = List.of(
                new QaHistoryItem("JB-T-001", "第一题", "回答一", List.of(), false));

        List<String> cleaned = scoringService.replaceQids(
                List.of("FE-S-999 这题没答好"), qaHistory);

        assertEquals("这道题 这题没答好", cleaned.get(0));
    }

    @Test
    @DisplayName("一条文案里出现多个编号，全部替换")
    void replaceMultipleQids() {
        List<QaHistoryItem> qaHistory = List.of(
                new QaHistoryItem("JB-T-001", "第一题", "回答一", List.of(), false),
                new QaHistoryItem("JB-P-002", "第二题", "回答二", List.of(), false));

        List<String> cleaned = scoringService.replaceQids(
                List.of("JB-T-001 讲得不错，但 JB-P-002 缺少细节"), qaHistory);

        assertEquals("第 1 题 讲得不错，但 第 2 题 缺少细节", cleaned.get(0));
    }

    @Test
    @DisplayName("新岗位题号 TD / DA 也会被换成「第 N 题」")
    void replaceQidForNewPositions() {
        List<QaHistoryItem> qaHistory = List.of(
                new QaHistoryItem("TD-T-001", "测试开发题一", "回答一", List.of(), false),
                new QaHistoryItem("DA-P-002", "数据开发题二", "回答二", List.of(), false));

        List<String> cleaned = scoringService.replaceQids(
                List.of("TD-T-001 没讲清边界值，DA-P-002 缺指标口径", "TD-S-999 是模型编的编号"), qaHistory);

        assertEquals("第 1 题 没讲清边界值，第 2 题 缺指标口径", cleaned.get(0));
        assertEquals("这道题 是模型编的编号", cleaned.get(1));
    }

    @Test
    @DisplayName("不含编号、空列表、null 元素都安全")
    void replaceQidsIsSafe() {
        List<QaHistoryItem> qaHistory = List.of(
                new QaHistoryItem("JB-T-001", "第一题", "回答一", List.of(), false));

        assertEquals(List.of(), scoringService.replaceQids(null, qaHistory));
        assertEquals(List.of(), scoringService.replaceQids(List.of(), qaHistory));
        assertEquals(List.of("没有编号的正常文案"),
                scoringService.replaceQids(List.of("没有编号的正常文案"), qaHistory));
        // null 元素应被跳过，不产生 NPE
        assertEquals(List.of("有内容的"),
                scoringService.replaceQids(java.util.Arrays.asList(null, "有内容的"), qaHistory));
    }
}
