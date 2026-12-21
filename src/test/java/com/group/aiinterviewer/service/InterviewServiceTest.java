package com.group.aiinterviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.group.aiinterviewer.model.AnswerRecord;
import com.group.aiinterviewer.model.Question;
import com.group.aiinterviewer.model.Session;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 决策层与抽题逻辑的纯单元测试（<b>不启动 Spring 容器、不调大模型、不花钱</b>）。
 *
 * <p>解决的问题：面试流程最核心的是"这次作答之后该追问、换题还是结束"这四条规则。
 * 这四条规则如果靠手点接口来验证，每次都要建会话、等模型，又慢又不稳定；
 * 而 {@code decide(...)} 的最后一个参数是一个"决策器接口"，
 * 测试里传一个假的实现，就能在毫秒级把 4 条规则全测一遍。</p>
 *
 * <p>这也为 T-A-08 的 pytest/JUnit 冒烟测试铺路：决策逻辑与 HTTP、与模型彻底解耦，
 * 才可能写出又快又稳的测试。</p>
 */
class InterviewServiceTest {

    /** 每个测试用独立的临时目录放会话文件，互不干扰、也不污染仓库。 */
    @TempDir
    Path tempDir;

    private QuestionBankService questionBankService;
    private InterviewService interviewService;

    /**
     * 每个测试前重建一套依赖。
     *
     * <p>注意题库目录故意传一个<b>不存在</b>的目录：这样一定会走 classpath 里的兜底 8 题，
     * 测试结果不会被 B 同学后续替换的题库内容影响（否则 B 一改数据，测试就红了）。</p>
     */
    @BeforeEach
    void setUp() {
        questionBankService = new QuestionBankService("./data-dir-must-not-exist");
        SessionStore sessionStore = new SessionStore(tempDir.resolve("sessions").toString());
        PositionService positionService = new PositionService();
        // 这个 LlmService 没配 Key，一旦被调用就会抛 LLM_UNAVAILABLE；
        // 规则分支的测试用"假决策器"顶替模型，所以它不会被真正调用。
        LlmService llmService = new LlmService("", "https://api.deepseek.com", "deepseek-chat");
        // 知识库故意指向一个不存在的目录：本类测的是决策规则，不需要 RAG 参与，
        // 同时顺带保证"知识库缺失不能影响面试主流程"
        RagService ragService = new RagService(tempDir.resolve("knowledge_base").toString());
        ScoringService scoringService = new ScoringService(
                llmService, positionService, questionBankService, ragService, 8);
        interviewService = new InterviewService(
                questionBankService, sessionStore, positionService, llmService, scoringService, 8);
        // 随机闸门默认固定为"永远放行"：追问规则相关的旧用例不受随机数影响，才不会偶发红
        interviewService.randomRoll = () -> 0.0;
    }

    // ==========================================================
    // 4 条规则分支
    // ==========================================================

    @Test
    @DisplayName("规则：答满 8 题 → finish（且不调用模型）")
    void finishWhenAllQuestionsAnswered() {
        Session session = newSession();
        Question question = javaBackendQuestions().get(0);

        // 先造 7 条历史作答，本次提交就是第 8 条
        for (int i = 0; i < 7; i++) {
            session.getAnswers().add(new AnswerRecord("JB-T-90" + i, "历史第 " + i + " 题", "一段足够长的历史回答内容", 1));
        }

        InterviewService.Decision decision = interviewService.decide(
                session, question, "这是一段足够长的回答，把原理和边界条件都讲到了", failingDecider());

        assertEquals(InterviewService.NEXT_FINISH, decision.next());
        assertEquals(8, session.getAnswers().size());
    }

    @Test
    @DisplayName("规则：回答「不知道」→ next_question + abandoned（且不调用模型）")
    void nextQuestionWhenStudentGivesUp() {
        Session session = newSession();
        Question question = javaBackendQuestions().get(0);

        InterviewService.Decision decision = interviewService.decide(session, question, "不知道", failingDecider());

        assertEquals(InterviewService.NEXT_QUESTION, decision.next());
        assertTrue(decision.abandoned());
        assertTrue(session.getAnswers().get(0).isAbandoned());
        String feedback = session.getAnswers().get(0).getFeedback();
        assertFalse(feedback.isBlank());
        assertTrue(feedback.contains("方向想一想"), "放弃作答要给引导而不是只换题，实际=" + feedback);
        assertTrue(feedback.contains("换一道题继续"), "引导后要说明换题，实际=" + feedback);
    }

    @Test
    @DisplayName("规则：长回答里只是提到「没做过」但讲了别的内容 → 不算放弃，交给模型")
    void notAbandonedWhenLongAnswerMerelyMentionsKeyword() {
        Session session = newSession();
        Question question = javaBackendQuestions().get(0);
        String answer = "这个功能我真的没做过，当时是组里另外一位同学负责的这一块内容，"
                + "不过我理解应该是用消息队列削峰，再异步落库";

        InterviewService.Decision decision = interviewService.decide(
                session, question, answer, followUpDecider("嗯，那削峰之后怎么保证不丢消息？"));

        assertFalse(decision.abandoned(), "长回答里有实质内容，不该被判成放弃");
        assertFalse(session.getAnswers().get(0).isAbandoned());
        assertEquals(InterviewService.NEXT_FOLLOW_UP, decision.next(), "应该正常进入追问");
    }

    @Test
    @DisplayName("回归：「BFC 元素不会和浮动元素重叠」不能因为含「不会」被判成放弃")
    void notAbandonedWhenAnswerSaysCannotOverlap() {
        Session session = newSession();
        Question question = javaBackendQuestions().get(0);
        // 这就是线上截图里被误判的那类回答：70 多字，正经回答，只因为含「不会」
        String answer = "BFC 元素不会和浮动元素重叠，因此可以实现左侧浮动、右侧自适应的两栏布局，"
                + "触发方式有 float、position:absolute、display:flow-root 这些";

        InterviewService.Decision decision = interviewService.decide(
                session, question, answer, followUpDecider("那 display:flow-root 和 overflow:hidden 有什么区别？"));

        assertFalse(decision.abandoned(), "正经回答被误判成放弃，就是「莫名其妙换下一题」的根因");
        assertFalse(session.getAnswers().get(0).isAbandoned());
        assertEquals(InterviewService.NEXT_FOLLOW_UP, decision.next());
    }

    @Test
    @DisplayName("规则：本题已追问 2 次 → 压回 next_question，但点评要用模型针对回答说的话")
    void nextQuestionWhenFollowUpLimitReached() {
        Session session = newSession();
        Question question = javaBackendQuestions().get(0);
        session.setFollowUpCount(2);

        // 模型"还想追问"，但追问次数是硬上限，必须被压回下一题
        InterviewService.Decision decision = interviewService.decide(
                session, question, "它靠 CAS 加桶级别的锁，只锁当前那个桶，所以并发度比锁整张表高很多",
                followUpDecider("那扩容的时候呢？"));

        assertEquals(InterviewService.NEXT_QUESTION, decision.next(), "追问次数到上限必须换题");
        assertFalse(decision.abandoned());
        assertEquals(STUB_FEEDBACK, decision.feedback(),
                "到上限时不能甩固定套话，要用模型针对这次回答给的点评");
    }

    @Test
    @DisplayName("规则：回答只有四个字也不限制 → 正常交给模型追问，不记 abandoned")
    void shortAnswerStillGoesToModelInsteadOfSwitchingQuestion() {
        Session session = newSession();
        Question question = javaBackendQuestions().get(0);

        InterviewService.Decision decision = interviewService.decide(
                session, question, "线程安全", followUpDecider("线程安全具体是指什么？为什么 HashMap 不是？"));

        assertEquals(InterviewService.NEXT_FOLLOW_UP, decision.next(),
                "取消字数限制后，短回答应该正常进入追问，而不是被系统直接换题");
        assertFalse(decision.abandoned());
        assertFalse(session.getAnswers().get(0).isAbandoned());
    }

    @Test
    @DisplayName("决策层：追问上限那一轮必须把 closing=true 交给决策器")
    void decidePropagatesClosingFlagToDecider() {
        Session session = newSession();
        Question question = javaBackendQuestions().get(0);
        session.setFollowUpCount(2);

        List<Boolean> seen = new ArrayList<>();
        InterviewService.FollowUpDecider decider = new InterviewService.FollowUpDecider() {
            @Override
            public InterviewService.FollowUpDecision decide(Session s, Question q, String a) {
                seen.add(false);
                return new InterviewService.FollowUpDecision(false, "", "普通轮次点评");
            }

            @Override
            public InterviewService.FollowUpDecision decide(Session s, Question q, String a, boolean closing) {
                seen.add(closing);
                return new InterviewService.FollowUpDecision(false, "", "收尾点评");
            }
        };

        InterviewService.Decision decision = interviewService.decide(
                session, question, "这是一段正常长度的回答，把原理讲清楚了", decider);

        assertEquals(List.of(true), seen, "到追问上限时，closing 必须是 true，且只调用一次");
        assertEquals("收尾点评", decision.feedback());
    }

    @Test
    @DisplayName("回归：生产决策器必须真的实现 4 参数重载（用方法引用会把 closing 静默丢掉）")
    void productionDeciderOverridesClosingOverload() throws NoSuchMethodException {
        // 坑的成因：this::modelFollowUp 绑定的是接口的单抽象方法（3 参数版），
        // decide(..., closing) 于是走进接口 default、closing 被丢掉，
        // 结果「追问上限」那一轮模型拿到的还是普通 prompt，收尾指令没进得去。
        InterviewService.FollowUpDecider production = interviewService.modelDecider();
        var fourArg = production.getClass().getMethod(
                "decide", Session.class, Question.class, String.class, boolean.class);

        assertNotEquals(InterviewService.FollowUpDecider.class, fourArg.getDeclaringClass(),
                "modelDecider() 必须自己实现 4 参数版本，不能退回接口默认实现");
    }

    @Test
    @DisplayName("放弃判定：整句说放弃才算，句子里带放弃词不算")
    void isAbandonOnlyWhenWholeAnswerIsGivingUp() {
        // 算放弃：整句就是在说不会
        assertTrue(interviewService.isAbandon("不知道"));
        assertTrue(interviewService.isAbandon("不知道。"));
        assertTrue(interviewService.isAbandon("这个我是真的不知道啊"));
        assertTrue(interviewService.isAbandon("不会"));
        assertTrue(interviewService.isAbandon("不好意思，这题没学过"));
        assertTrue(interviewService.isAbandon("跳过吧"));

        // 不算放弃：正经回答里天然会出现「不会 / 没做过 / 忘了」
        assertFalse(interviewService.isAbandon("BFC 元素不会和浮动元素重叠，因此可以实现左侧浮动"));
        assertFalse(interviewService.isAbandon("不会阻塞主线程，因为用的是异步回调"));
        assertFalse(interviewService.isAbandon("没做过这个功能，但我理解要用消息队列削峰"));
        // 不算放弃：压根没提放弃词（哪怕只有四个字，也不限制字数）
        assertFalse(interviewService.isAbandon("线程安全"));
        assertFalse(interviewService.isAbandon(""));
        assertFalse(interviewService.isAbandon(null));
    }

    @Test
    @DisplayName("规则：同一道题的追问轮次不消耗题数配额")
    void followUpRoundsDoNotConsumeQuestionQuota() {
        Session session = newSession();
        Question question = javaBackendQuestions().get(0);

        // 同一道题已经答了 7 轮（1 次首答 + 若干追问），加上本次共 8 次作答，
        // 但「不同的题」只有 1 道 —— 按旧口径会被判成答满 8 题直接结束，这是 bug
        for (int i = 0; i < 7; i++) {
            session.getAnswers().add(
                    new AnswerRecord(question.id(), question.question(), "同一道题的一次作答内容", i + 1));
        }
        // 这道题的追问轮次已经用满，本次作答必然走到「追问上限」规则分支
        session.setFollowUpCount(2);

        InterviewService.Decision decision = interviewService.decide(
                session, question, "这是一段足够长的回答，把原理和边界条件都讲到了",
                followUpDecider("顺便问一下，这道题还有别的坑吗？"));

        assertNotEquals(InterviewService.NEXT_FINISH, decision.next());
        assertEquals(InterviewService.NEXT_QUESTION, decision.next());
    }

    @Test
    @DisplayName("规则：交给模型判断，模型说追问 → follow_up")
    void followUpWhenModelAsksForIt() {
        Session session = newSession();
        Question question = javaBackendQuestions().get(0);

        InterviewService.Decision decision = interviewService.decide(
                session, question, "这是一段足够长的回答，把原理和边界条件都讲到了",
                (currentSession, currentQuestion, answer) ->
                        new InterviewService.FollowUpDecision(true, "那 JVM 里对象是在哪块内存分配的？", "讲了分区但没说对象分配"));

        assertEquals(InterviewService.NEXT_FOLLOW_UP, decision.next());
        assertEquals("那 JVM 里对象是在哪块内存分配的？", decision.followUpText());
        assertEquals("讲了分区但没说对象分配", decision.feedback());
        assertFalse(decision.degraded(), "正常追问不是降级");
    }

    @Test
    @DisplayName("随机追问闸门：未放行 → 换下一题，模型想追问的断头点评换成中性过渡")
    void randomGateDeniesFollowUpAndReplacesDanglingCritique() {
        Session session = newSession();
        Question question = javaBackendQuestions().get(0);
        interviewService.randomRoll = () -> 0.5; // 第 1 次追问阈值 0.5，等于阈值不放行

        InterviewService.Decision decision = interviewService.decide(
                session, question, "这是一段足够长的回答，把原理和边界条件都讲到了",
                followUpDecider("那 JVM 里对象是在哪块内存分配的？"));

        assertEquals(InterviewService.NEXT_QUESTION, decision.next(), "闸门未放行应直接换题");
        assertNull(decision.followUpText());
        assertEquals("收到，我们看下一题。", decision.feedback(),
                "未放行追问时不能把“但没说…”式点评原样丢出去，应换成中性过渡");
        assertEquals(0, session.getFollowUpCount(), "未追问，追问计数不应增加");
    }

    @Test
    @DisplayName("随机追问闸门：先摇点再调模型，未放行时把 followUpAllowed=false 传给决策器")
    void randomGateIsDecidedBeforeModelCall() {
        Session session = newSession();
        Question question = javaBackendQuestions().get(0);
        interviewService.randomRoll = () -> 0.5; // 未放行

        List<Boolean> allowedFlags = new ArrayList<>();
        InterviewService.FollowUpDecider decider = new InterviewService.FollowUpDecider() {
            @Override
            public InterviewService.FollowUpDecision decide(Session s, Question q, String a) {
                throw new AssertionError("应该走带 followUpAllowed 标记的 5 参重载");
            }

            @Override
            public InterviewService.FollowUpDecision decide(Session s, Question q, String a,
                                                           boolean closing, boolean followUpAllowed) {
                allowedFlags.add(followUpAllowed);
                return new InterviewService.FollowUpDecision(false, "", "这块讲到了重点，我们看下一题。");
            }
        };

        InterviewService.Decision denied = interviewService.decide(
                session, question, "这是一段足够长的回答，把原理和边界条件都讲到了", decider);

        assertEquals(List.of(false), allowedFlags, "闸门未放行时决策器必须拿到 followUpAllowed=false");
        assertEquals(InterviewService.NEXT_QUESTION, denied.next());
        assertEquals("这块讲到了重点，我们看下一题。", denied.feedback(),
                "模型按“不追问”口径给的正常收尾点评要保留");

        Session allowedSession = newSession();
        interviewService.randomRoll = () -> 0.1; // 放行
        allowedFlags.clear();
        interviewService.decide(allowedSession, question,
                "这是一段足够长的回答，把原理和边界条件都讲到了", decider);
        assertEquals(List.of(true), allowedFlags, "闸门放行时决策器应拿到 followUpAllowed=true");
    }

    @Test
    @DisplayName("未放行追问：模型仍写出“但没说…”式断头点评 → 换成中性过渡")
    void gateDeniedReplacesOpenCritiqueFeedback() {
        Session session = newSession();
        Question question = javaBackendQuestions().get(0);
        interviewService.randomRoll = () -> 0.5;

        InterviewService.Decision decision = interviewService.decide(
                session, question, "这是一段足够长的回答，把原理和边界条件都讲到了",
                (s, q, a) -> new InterviewService.FollowUpDecision(false, "",
                        "async/await 用法你提到了场景，但没说具体控制逻辑。"));

        assertEquals(InterviewService.NEXT_QUESTION, decision.next());
        assertEquals("收到，我们看下一题。", decision.feedback(),
                "“但没说…”式点评在不追问时不能原样显示");
        assertEquals("收到，我们看下一题。", session.getAnswers().get(0).getFeedback(),
                "会话里记录的点评也必须是替换后的过渡句");
    }

    @Test
    @DisplayName("随机追问闸门概率：第 1 次 0.5、第 2 次 0.25，逐次收紧")
    void randomGateThresholdsTightenOnSecondFollowUp() {
        interviewService.randomRoll = () -> 0.5;
        assertFalse(interviewService.allowFollowUpByChance(0), "第 1 次：0.5 < 0.5 不成立");
        assertFalse(interviewService.allowFollowUpByChance(1), "第 2 次：0.5 < 0.25 不成立");

        interviewService.randomRoll = () -> 0.3;
        assertTrue(interviewService.allowFollowUpByChance(0), "第 1 次：0.3 < 0.5 放行");
        assertFalse(interviewService.allowFollowUpByChance(1), "第 2 次：0.3 < 0.25 不成立，闸门更紧");

        interviewService.randomRoll = () -> 0.24;
        assertTrue(interviewService.allowFollowUpByChance(0));
        assertTrue(interviewService.allowFollowUpByChance(1), "0.24 < 0.25 才放行第 2 次追问");
    }

    @Test
    @DisplayName("降级：模型抛异常 → 仍是 next_question，不把异常抛给接口")
    void degradeWhenModelThrows() {
        Session session = newSession();
        Question question = javaBackendQuestions().get(0);

        InterviewService.Decision decision = interviewService.decide(
                session, question, "这是一段足够长的回答，把原理和边界条件都讲到了",
                (currentSession, currentQuestion, answer) -> {
                    throw new IllegalStateException("模拟大模型超时");
                });

        assertEquals(InterviewService.NEXT_QUESTION, decision.next());
        assertEquals("收到，我们看下一题。", decision.feedback());
        assertTrue(decision.degraded(), "模型抛异常时必须标记 degraded=true，前端才能给重试/刷新提示");
    }

    // ==========================================================
    // 模型输出解析容错（最容易崩的地方）
    // ==========================================================

    @Test
    @DisplayName("解析容错：代码围栏 + 前后废话也能解析出 JSON")
    void parseToleratesCodeFenceAndChatter() {
        String raw = "好的，我的判断如下：\n```json\n"
                + "{\"should_follow_up\": true, \"follow_up_text\": \"那 JVM 里对象是怎么分配的？\", \"feedback\": \"讲了分区但没说分配\"}\n"
                + "```\n以上，请继续。";

        InterviewService.FollowUpDecision decision = interviewService.parseFollowUpDecision(raw);

        assertTrue(decision.shouldFollowUp());
        assertEquals("那 JVM 里对象是怎么分配的？", decision.followUpText());
        assertEquals("讲了分区但没说分配", decision.feedback());
    }

    @Test
    @DisplayName("解析容错：模型返回纯文本（不是 JSON）→ 降级为不追问")
    void parseDegradesOnGarbage() {
        InterviewService.FollowUpDecision decision = interviewService.parseFollowUpDecision("我觉得这个问题回答得还行吧");

        assertFalse(decision.shouldFollowUp());
        assertEquals("收到，我们看下一题。", decision.feedback());
        assertTrue(decision.fallback(), "模型输出不是 JSON 也属于降级");
    }

    @Test
    @DisplayName("解析容错：should_follow_up=false 时不追问")
    void parseHandlesNoFollowUp() {
        InterviewService.FollowUpDecision decision =
                interviewService.parseFollowUpDecision("{\"should_follow_up\": false, \"follow_up_text\": \"\", \"feedback\": \"比较完整\"}");

        assertFalse(decision.shouldFollowUp());
        assertEquals("比较完整", decision.feedback());
        assertFalse(decision.fallback(), "正常解析出的结果不是降级");
    }

    // ==========================================================
    // 抽题
    // ==========================================================

    @Test
    @DisplayName("抽题：同一岗位连续抽 5 次不重复，且只抽本岗位的题")
    void pickQuestionNeverRepeatsWithinPool() {
        Session session = newSession();

        Set<String> pickedIds = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            Question picked = interviewService.pickQuestion(session);
            assertEquals("java-backend", picked.position(), "不能抽到别的岗位的题");
            pickedIds.add(picked.id());
        }

        assertEquals(5, pickedIds.size(), "兜底题库里 java-backend 有 5 道，抽 5 次应该全不重复");
        assertEquals(5, session.getAsked().size());
        assertEquals(0, session.getFollowUpCount(), "换题后追问次数必须归零");
    }

    @Test
    @DisplayName("抽题：题池抽干后重复最早的题，而不是报错")
    void pickQuestionRepeatsOldestWhenPoolExhausted() {
        Session session = newSession();
        String firstPicked = interviewService.pickQuestion(session).id();
        for (int i = 0; i < 4; i++) {
            interviewService.pickQuestion(session);
        }

        Question repeated = interviewService.pickQuestion(session);

        assertEquals(firstPicked, repeated.id(), "题池抽干后应重复最早那道，不能让前端拿 500");
        assertEquals(5, session.getAsked().size(), "重复题不应再追加进 asked");
    }

    // ==========================================================
    // 测试辅助
    // ==========================================================

    /**
     * 造一个 java-backend 岗位的空会话（不落盘，纯内存测试）。
     *
     * @return 会话
     */
    private Session newSession() {
        Session session = new Session();
        session.setId("test0001");
        session.setPositionId("java-backend");
        session.setCreatedAt(System.currentTimeMillis());
        return session;
    }

    /**
     * @return 兜底题库里 java-backend 的题目
     */
    private List<Question> javaBackendQuestions() {
        List<Question> questions = questionBankService.byPosition("java-backend");
        assertFalse(questions.isEmpty(), "兜底题库必须有 java-backend 的题");
        return questions;
    }

    /**
     * 一个"一旦被调用就说明规则没生效"的假决策器。
     *
     * <p>抛 AssertionError（Error 而不是 RuntimeException），
     * 这样即使 {@code decide} 里对 RuntimeException 做了降级捕获，也躲不过这个断言失败。</p>
     *
     * @return 假决策器
     */
    private InterviewService.FollowUpDecider failingDecider() {
        return (session, question, answerText) -> {
            throw new AssertionError("规则已经命中时不应该调用大模型");
        };
    }

    /** 假决策器统一返回的点评，用来断言"用的是模型的点评而不是固定套话"。 */
    private static final String STUB_FEEDBACK = "针对这次回答的点评";

    /**
     * 一个"总是决定追问"的假决策器。
     *
     * <p>用来测两种情况：<br>
     * ① 正常轮次里应该真的进入追问；<br>
     * ② 追问次数到上限时，即使它说要追问，也必须被压回下一题。</p>
     *
     * @param followUpText 假决策器给出的追问文本
     * @return 假决策器
     */
    private InterviewService.FollowUpDecider followUpDecider(String followUpText) {
        return (session, question, answerText) ->
                new InterviewService.FollowUpDecision(true, followUpText, STUB_FEEDBACK);
    }
}
