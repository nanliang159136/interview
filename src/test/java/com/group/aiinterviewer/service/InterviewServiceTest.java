package com.group.aiinterviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.group.aiinterviewer.model.AnswerRecord;
import com.group.aiinterviewer.model.Question;
import com.group.aiinterviewer.model.Session;
import java.nio.file.Path;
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
        assertFalse(session.getAnswers().get(0).getFeedback().isBlank());
    }

    @Test
    @DisplayName("规则：字数够但含「没做过」也算放弃")
    void abandonedWhenAnswerIsLongButContainsKeyword() {
        Session session = newSession();
        Question question = javaBackendQuestions().get(0);

        InterviewService.Decision decision = interviewService.decide(
                session, question, "这个功能我真的没做过，当时是组里另外一位同学负责的这一块内容", failingDecider());

        assertEquals(InterviewService.NEXT_QUESTION, decision.next());
        assertTrue(decision.abandoned());
    }

    @Test
    @DisplayName("规则：本题已追问 2 次 → next_question（且不调用模型）")
    void nextQuestionWhenFollowUpLimitReached() {
        Session session = newSession();
        Question question = javaBackendQuestions().get(0);
        session.setFollowUpCount(2);

        InterviewService.Decision decision = interviewService.decide(
                session, question, "这是一段足够长的回答，把原理和边界条件都讲到了", failingDecider());

        assertEquals(InterviewService.NEXT_QUESTION, decision.next());
        assertFalse(decision.abandoned());
    }

    @Test
    @DisplayName("规则：回答太短但没说放弃 → 换题，且不记 abandoned")
    void nextQuestionWhenAnswerTooShortButNotAbandoned() {
        Session session = newSession();
        Question question = javaBackendQuestions().get(0);

        InterviewService.Decision decision = interviewService.decide(session, question, "线程安全", failingDecider());

        assertEquals(InterviewService.NEXT_QUESTION, decision.next());
        assertFalse(decision.abandoned());
        assertFalse(session.getAnswers().get(0).isAbandoned());
        assertFalse(session.getAnswers().get(0).getFeedback().isBlank());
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
        // 这道题的追问轮次已经用满，本次作答必然走到「追问上限」规则分支（不调模型）
        session.setFollowUpCount(2);

        InterviewService.Decision decision = interviewService.decide(
                session, question, "这是一段足够长的回答，把原理和边界条件都讲到了", failingDecider());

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
    }

    @Test
    @DisplayName("解析容错：should_follow_up=false 时不追问")
    void parseHandlesNoFollowUp() {
        InterviewService.FollowUpDecision decision =
                interviewService.parseFollowUpDecision("{\"should_follow_up\": false, \"follow_up_text\": \"\", \"feedback\": \"比较完整\"}");

        assertFalse(decision.shouldFollowUp());
        assertEquals("比较完整", decision.feedback());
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
}
