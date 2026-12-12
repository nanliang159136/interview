package com.group.aiinterviewer.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.group.aiinterviewer.common.ApiException;
import com.group.aiinterviewer.model.AnswerRecord;
import com.group.aiinterviewer.model.Question;
import com.group.aiinterviewer.model.Report;
import com.group.aiinterviewer.model.Session;
import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 面试流程状态机 —— 出题、记录作答、判断是否追问。
 *
 * <p>解决的问题：一个模拟面试就是一台状态机（出题 → 作答 → 判断 → 追问/下一题 → 结束），
 * 这台机器如果写在 Controller 里，路由代码会变成几百行意大利面。所以：
 * Controller 只做"收请求、转成 JSON"，所有业务判断都在本类。</p>
 *
 * <p><b>本类最重要的一条设计原则：规则层优先于模型层。</b>
 * 能靠规则判断的（答太短、说不知道、追问次数到上限、题目答满）就不要调大模型。
 * 理由有三：① 快（毫秒级 vs 几秒）；② 省钱（每次调用都算 token）；
 * ③ 稳（大模型挂了、超时了，面试流程照样能往下走）—— 这是答辩最容易被问到的点。</p>
 *
 * <p><b>契约铁律</b>：作答接口无论发生什么（模型超时、返回乱码、抛异常），
 * 都必须返回 200，且 {@code next} 只能是 follow_up / next_question / finish 三者之一。
 * 因此模型层外面套了 try/catch，一切异常都降级为"下一题"。</p>
 */
@Service
public class InterviewService {

    private static final Logger log = LoggerFactory.getLogger(InterviewService.class);

    /** 决策结果：追问同一道题。 */
    public static final String NEXT_FOLLOW_UP = "follow_up";

    /** 决策结果：换下一道题。 */
    public static final String NEXT_QUESTION = "next_question";

    /** 决策结果：面试结束。 */
    public static final String NEXT_FINISH = "finish";

    /** 同一道题最多追问 2 次（契约规定）。 */
    private static final int MAX_FOLLOW_UP_COUNT = 2;

    /**
     * 同一道题最多几轮作答（首次作答 + 追问轮次）。
     *
     * <p>用来给「总作答次数」封顶：正常情况下面试按「答够 8 道不同的题」结束，
     * 但如果学生每道题都被追问到上限，8 道题最多会产生 24 次作答。
     * 没有这个兜底，理论上限就是无限（模型一直追问就停不下来）。</p>
     */
    private static final int MAX_ROUNDS_PER_QUESTION = 1 + MAX_FOLLOW_UP_COUNT;

    /**
     * 回答短于这个字数（trim 后）视为「过于简短」。
     *
     * <p><b>注意它已经不再等同于「放弃作答」</b>：早先的实现把这个条件当成放弃，
     * 结果学生只打了四个字（比如「线程安全」）就被记成 abandoned，报告直接变成 partial，
     * 而且题目被悄悄换掉、连一句点评都没有 —— 实测这个体验非常糟。
     * 现在的处理是：短答案只是「不追问、直接换题」，不记 abandoned。</p>
     */
    private static final int MIN_ANSWER_LENGTH = 10;

    /** 命中这些词就认为学生放弃作答（这才是真正的 abandoned）。 */
    private static final List<String> ABANDON_KEYWORDS =
            List.of("不知道", "不会", "没做过", "忘了", "跳过");

    /** 模型没给点评时的兜底文案。 */
    private static final String DEFAULT_FEEDBACK_NEXT_QUESTION = "收到，我们看下一题。";

    /** 追问时模型没给点评的兜底文案。 */
    private static final String DEFAULT_FEEDBACK_FOLLOW_UP = "好，我们再深入一点。";

    /** 追问判断的温度：稍高一点让追问更灵活（评分才需要低温稳定）。 */
    private static final double FOLLOW_UP_TEMPERATURE = 0.8;

    /**
     * 单次作答的字数上限。
     *
     * <p>为什么要有上限：作答文本会被拼进追问判断和评分报告的 prompt（还带 200 字答案进检索词）。
     * 前端如果误把整篇文章传进来（粘错、或者恶意刷），一次请求就能把 prompt 撑爆，
     * 直接导致模型超时、token 费用飙升，日志也会被几万字刷满。
     * 10000 字对学生口述式作答已经非常宽松（正常人一分钟说 200 字左右）。</p>
     */
    private static final int MAX_ANSWER_LENGTH = 10_000;

    /** 追问判断输出的固定错误码文案（解析失败时用）。 */
    private static final String DEGRADED_FEEDBACK = DEFAULT_FEEDBACK_NEXT_QUESTION;

    private final QuestionBankService questionBankService;
    private final SessionStore sessionStore;
    private final PositionService positionService;
    private final LlmService llmService;

    /** 评分报告服务（T-A-05）：生成四维评分 + 亮点/不足/建议，失败时降级为规则版 */
    private final ScoringService scoringService;

    /** 一场面试总共几道题（契约里 total_questions 固定 8）。 */
    private final int totalQuestions;

    /** 面试官人设 system prompt（prompts/interviewer.md 的内容）。 */
    private final String interviewerPrompt;

    /** 追问判断指令模板（prompts/follow_up.md 的内容，含 {{占位符}}）。 */
    private final String followUpPromptTemplate;

    /** 解析模型输出用。 */
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 构造器注入依赖，并加载两个 Prompt 文件。
     *
     * <p>Prompt 读不到不报错，退化为内置的简化版并打 warn ——
     * 因为"prompt 文件丢了"不应该导致整个后端起不来。</p>
     *
     * @param questionBankService 题库
     * @param sessionStore        会话存储
     * @param positionService     岗位数据（取岗位名和 focus）
     * @param llmService          大模型出口
     * @param scoringService      评分报告服务
     * @param totalQuestions      一场面试的题目总数，来自 app.total-questions，默认 8
     */
    public InterviewService(QuestionBankService questionBankService,
                            SessionStore sessionStore,
                            PositionService positionService,
                            LlmService llmService,
                            ScoringService scoringService,
                            @Value("${app.total-questions:8}") int totalQuestions) {
        this.questionBankService = questionBankService;
        this.sessionStore = sessionStore;
        this.positionService = positionService;
        this.scoringService = scoringService;
        this.llmService = llmService;
        this.totalQuestions = totalQuestions <= 0 ? 8 : totalQuestions;

        String interviewer = readPrompt("/prompts/interviewer.md");
        if (interviewer == null) {
            log.warn("未找到 prompts/interviewer.md，已改用内置简化版面试官人设");
            interviewer = DEFAULT_INTERVIEWER_PROMPT;
        }
        String followUp = readPrompt("/prompts/follow_up.md");
        if (followUp == null) {
            log.warn("未找到 prompts/follow_up.md，已改用内置简化版追问指令");
            followUp = DEFAULT_FOLLOW_UP_PROMPT;
        }
        this.interviewerPrompt = interviewer;
        this.followUpPromptTemplate = followUp;
    }

    // ==========================================================
    // 对外接口 1：创建会话
    // ==========================================================

    /**
     * 创建一场面试，并立刻抽出第一题（这样前端 POST 完就能直接 GET 到题）。
     *
     * @param positionId 岗位 id
     * @return 创建结果：session_id / position_id / total_questions
     */
    public CreateSessionResult createSession(String positionId) {
        String normalized = positionId == null ? "" : positionId.trim();
        if (normalized.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "position_id 不能为空");
        }
        if (positionService.findById(normalized).isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                    "不支持的岗位 position_id：" + normalized + "，当前支持 java-backend、web-frontend");
        }

        Session session = sessionStore.create(normalized);
        // 对新建的 session 加锁不是必须的（没有别的线程能看到它），但保持"改状态就加锁"的统一习惯
        synchronized (session) {
            pickQuestion(session);
            sessionStore.save(session);
        }
        return new CreateSessionResult(session.getId(), normalized, totalQuestions);
    }

    // ==========================================================
    // 对外接口 2：取当前题（幂等）
    // ==========================================================

    /**
     * 取当前题。
     *
     * <p><b>幂等</b>：{@code currentQid} 已经存在就原样返回，不抽新题、不改 asked。
     * 这样前端刷新页面时不会"跳题"（同一个会话刷新 10 次还是同一道题）。</p>
     *
     * <p>如果追问已经发生过（followUpCount &gt; 0），返回的是<b>最后那句追问</b>、
     * round 为当前轮次、is_follow_up 为 true —— 这样刷新后前端显示的仍然是"面试官刚才问的那句"，
     * 而不是把话题拉回原题。这一处比契约示例多做了一点，但方向一致且更符合"刷新不跳"的本意。</p>
     *
     * @param sessionId 会话 id
     * @return 当前题视图
     */
    public QuestionView currentQuestion(String sessionId) {
        Session session = sessionStore.getOrThrow(sessionId);
        synchronized (session) {
            Question question = session.getCurrentQid() == null
                    ? null
                    : questionBankService.findById(session.getCurrentQid()).orElse(null);

            if (question == null) {
                // 两种情况会走到这里：① 会话刚建好还没出题；② B 换了题库，当前题不在新题库里了
                question = pickQuestion(session);
                sessionStore.save(session);
            }
            return buildQuestionView(session, question, currentQuestionText(session, question));
        }
    }

    // ==========================================================
    // 对外接口 3：提交作答
    // ==========================================================

    /**
     * 提交一次作答，返回点评 + 下一步动作 + （下一题或追问的）题目视图。
     *
     * @param sessionId  会话 id
     * @param qid        学生作答的题目 id
     * @param answerText 作答文本
     * @return 作答结果
     */
    public AnswerResult answer(String sessionId, String qid, String answerText) {
        // 先验入参长度：太长的作答会把 prompt 和日志撑爆，属于"请求本身不合法"，优先于会话查找
        if (answerText != null && answerText.length() > MAX_ANSWER_LENGTH) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                    "作答文本过长（上限 " + MAX_ANSWER_LENGTH + " 字），请精简后再提交");
        }

        Session session = sessionStore.getOrThrow(sessionId);

        // qid 必须在题库里，否则是前端传错了（404 QUESTION_NOT_FOUND）
        Question answeredQuestion = questionBankService.findById(qid).orElseThrow(() -> new ApiException(
                HttpStatus.NOT_FOUND, "QUESTION_NOT_FOUND", "题目不存在或已失效：" + qid));

        String safeAnswer = answerText == null ? "" : answerText;

        synchronized (session) {
            // 已经结束的面试又被提交一次：直接再回一个 finish，让前端去报告页，不报错
            if (session.isFinished()) {
                log.info("会话 {} 已结束，忽略重复提交 qid={}", sessionId, qid);
                return new AnswerResult("本次面试已结束，正在为你生成报告。", NEXT_FINISH, null, null);
            }

            // 防错帧/重复提交：提交的题必须就是当前题
            if (!qid.equals(session.getCurrentQid())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                        "提交的题目与当前题目不一致，请刷新后重试");
            }

            Decision decision = decide(session, answeredQuestion, safeAnswer, this::modelFollowUp);
            AnswerResult result = assembleAnswerResult(session, answeredQuestion, decision);

            // 每次状态变更后立刻落盘（内存 + 磁盘双写，重启不丢）
            sessionStore.save(session);
            log.info("会话 {} 作答完成 qid={} 决策={} 追问次数={} 已答 {} 道不同题 / 共 {} 次作答",
                    sessionId, qid, decision.next(), session.getFollowUpCount(),
                    answeredQuestionCount(session), session.getAnswers().size());
            return result;
        }
    }

    // ==========================================================
    // 对外接口 4：结束面试 + 取报告（幂等）
    // ==========================================================

    /**
     * 结束面试并生成四维评分报告。
     *
     * <p><b>幂等</b>：{@code session.report != null} 就直接返回缓存，<b>绝不再调模型</b> ——
     * 契约要求"重复调用不重复扣费"，这也是前端刷新报告页不会二次花钱的保证。</p>
     *
     * <p>允许"没答满 8 题就结束"（前端可以提前点结束）：按实际答过的题出报告，
     * 一道没答时给 empty 报告（200，不是 500）。</p>
     *
     * @param sessionId 会话 id
     * @return 报告
     */
    public Report finish(String sessionId) {
        Session session = sessionStore.getOrThrow(sessionId);
        synchronized (session) {
            if (session.getReport() != null) {
                log.info("会话 {} 已有报告，直接返回缓存（幂等，不再调用模型）", sessionId);
                return session.getReport();
            }
            Report report = scoringService.generate(session);
            // 缓存 + 标记结束 + 落盘，三件事一起做，避免"报告生成了但没存"
            session.setReport(report);
            session.setFinished(true);
            sessionStore.save(session);
            log.info("会话 {} 报告已生成并缓存 status={} answered={}",
                    sessionId, report.status(), report.answeredCount());
            return report;
        }
    }

    /**
     * 取报告（幂等）。
     *
     * <p>有缓存直接返回；没有缓存时<b>现场按 finish 的逻辑生成一次</b>。
     * 为什么选"现场生成"而不是返回 409/404：前端如果直接刷新在报告页上（浏览器地址栏就是 /report），
     * 返回 404 会让用户看到一片空白；而生成一次会立刻缓存，与 finish 的结果完全一致，
     * 幂等性依然成立。副作用是这次 GET 会把会话标记为已结束（answered 之后再提交作答会返回 finish），
     * 这个行为与"报告已出、面试已结束"的语义是一致的，不会造成状态矛盾。</p>
     *
     * @param sessionId 会话 id
     * @return 报告
     */
    public Report getReport(String sessionId) {
        Session session = sessionStore.getOrThrow(sessionId);
        synchronized (session) {
            if (session.getReport() != null) {
                log.info("会话 {} 命中报告缓存（幂等，不再调用模型）", sessionId);
                return session.getReport();
            }
        }
        log.info("会话 {} 尚无报告，GET /report 触发现场生成（结果会缓存，后续不再调模型）", sessionId);
        return finish(sessionId);
    }

    // ==========================================================
    // 决策层（规则优先于模型）—— 单元测试直接测这里
    // ==========================================================

    /**
     * 决策：这次作答之后应该追问、换题还是结束？
     *
     * <p><b>判断顺序是刻意设计的，理由如下：</b></p>
     * <pre>
     * 1. 先把这次作答记账（answer / round / feedback / abandoned 由后续步骤回填）
     * 2. 答够 totalQuestions 道「不同题」→ finish   ← 必须最先判
     * 3. 命中放弃关键词 → next_question + abandoned（不调模型）
     * 4. 回答过于简短 → next_question（不调模型，但不算放弃）
     * 5. 本题追问次数到上限 → next_question（不调模型）
     * 6. 交给模型判断
     * </pre>
     *
     * <p>为什么「答够题数」要排在最前面：如果先判放弃，学生答最后一道题时说了句「不知道」，
     * 就会返回 next_question，可是题池已经没题了，前端会拿到一道重复题，看起来像卡死。
     * 所以「答够即终止」必须最先判。</p>
     *
     * <p>为什么第 4 步不记 abandoned：短答案和「放弃」是两回事。学生只打了四个字
     * （比如「线程安全」）说明表达能力不足，不代表他不会；把它记成 abandoned 会让
     * 整场报告退化成 partial，而且题目被静默换掉、没有一句点评，体验很糟。</p>
     *
     * @param session    会话（本方法会往里追加一条 AnswerRecord）
     * @param question   正在作答的题目
     * @param answerText 作答文本
     * @param decider    模型决策器（测试时可注入假实现，生产环境是 {@link #modelFollowUp}）
     * @return 决策结果
     */
    public Decision decide(Session session, Question question, String answerText, FollowUpDecider decider) {
        // —— 步骤 1：记账（不管后面怎么决策，这次作答都要留下痕迹）
        AnswerRecord record = new AnswerRecord(
                question.id(), question.question(), answerText, 1 + session.getFollowUpCount());
        session.getAnswers().add(record);

        // —— 步骤 2：答够 totalQuestions 道「不同的题」→ 结束面试
        // 口径是「不同题目数」而不是「作答次数」：追问属于同一道题的深挖，
        // 不该消耗题数配额。早先按作答次数判，实测一场 8 题只在 3 道题里打转
        // （每道题追问满 2 次就吃掉 3 格），报告还会出现「answered 3/8 但 status=done」的矛盾。
        int distinctAnswered = answeredQuestionCount(session);
        boolean reachedRoundLimit = session.getAnswers().size() >= totalQuestions * MAX_ROUNDS_PER_QUESTION;
        if (distinctAnswered >= totalQuestions || reachedRoundLimit) {
            log.info("规则命中：finished，跳过模型（已答 {} 道不同题 / 共 {} 次作答）",
                    distinctAnswered, session.getAnswers().size());
            // 最后一次作答同样是学生认真答的，不能一句评价都不给就说"全部答完了"，
            // 至少要让对方知道这次回答已被记录（详细的评价在报告里）。
            record.setFeedback("好，最后这道题我也记下了。现在为你生成完整报告。");
            return new Decision(NEXT_FINISH, false, record.getFeedback(), null);
        }

        // —— 步骤 3：明确表示放弃（命中「不知道/不会/没做过/忘了/跳过」）
        if (hitAbandonKeyword(answerText)) {
            log.info("规则命中：abandon，跳过模型");
            record.setAbandoned(true);
            record.setFeedback("看到这道题你没有展开，我们换一道继续。");
            return new Decision(NEXT_QUESTION, true, record.getFeedback(), null);
        }

        // —— 步骤 4：回答过于简短 → 不追问，但也不算放弃
        // 为什么不追问：素材太少，模型只能问出「能展开说说吗」这类空话，白花一次调用。
        // 为什么不记 abandoned：学生只是答得短，不是放弃。记成 abandoned 会让报告变成 partial，
        // 而且题目被静默换掉、一句点评都没有 —— 这是实测反馈里最伤体验的一点。
        if (isTooShort(answerText)) {
            log.info("规则命中：too_short，跳过模型（{} 字）",
                    answerText == null ? 0 : answerText.trim().length());
            record.setFeedback("这个回答比较简短，我们先看下一题。感兴趣的话可以在报告里对照参考答案。");
            return new Decision(NEXT_QUESTION, false, record.getFeedback(), null);
        }

        // —— 步骤 5：这道题的追问次数已经到上限
        if (session.getFollowUpCount() >= MAX_FOLLOW_UP_COUNT) {
            log.info("规则命中：follow_up_limit，跳过模型");
            record.setFeedback("这道题我们先聊到这儿。你刚才说的我记下来了，报告里会有具体评价，我们看下一题。");
            return new Decision(NEXT_QUESTION, false, record.getFeedback(), null);
        }

        // —— 步骤 6：交给模型判断（任何异常都降级，绝不让异常冒泡出接口）
        FollowUpDecision modelDecision;
        try {
            modelDecision = decider.decide(session, question, answerText);
        } catch (RuntimeException unexpected) {
            log.warn("追问判断调用模型失败，已降级为下一题：{}", unexpected.getMessage());
            modelDecision = FollowUpDecision.degraded();
        }
        if (modelDecision == null) {
            modelDecision = FollowUpDecision.degraded();
        }

        if (modelDecision.shouldFollowUp() && !modelDecision.followUpText().isBlank()) {
            String feedback = orDefault(modelDecision.feedback(), DEFAULT_FEEDBACK_FOLLOW_UP);
            record.setFeedback(feedback);
            return new Decision(NEXT_FOLLOW_UP, false, feedback, modelDecision.followUpText().trim());
        }

        String feedback = orDefault(modelDecision.feedback(), DEFAULT_FEEDBACK_NEXT_QUESTION);
        record.setFeedback(feedback);
        return new Decision(NEXT_QUESTION, false, feedback, null);
    }

    /**
     * 统计「已经答过多少道<b>不同的</b>题」（追问轮次不重复计数）。
     *
     * <p>这是结束面试的判定依据。为什么不用 {@code answers.size()}：
     * 那道题追问两次就占了三格，8 题会被 3 道题吃完。</p>
     *
     * @param session 会话
     * @return 不同题目数
     */
    private int answeredQuestionCount(Session session) {
        Set<String> qids = new HashSet<>();
        for (AnswerRecord record : session.getAnswers()) {
            if (record.getQid() != null) {
                qids.add(record.getQid());
            }
        }
        return qids.size();
    }

    /**
     * 回答是否过于简短（字数不足）。
     *
     * <p>只影响「要不要追问」，<b>不再等于放弃作答</b>。</p>
     *
     * @param answerText 作答文本
     * @return true 表示太短
     */
    boolean isTooShort(String answerText) {
        String trimmed = answerText == null ? "" : answerText.trim();
        return trimmed.length() < MIN_ANSWER_LENGTH;
    }

    /**
     * 回答里是否出现明确的放弃信号（「不知道/不会/没做过/忘了/跳过」）。
     *
     * <p>只有这个条件才把作答标记为 abandoned —— 报告的 partial 状态依赖它。</p>
     *
     * @param answerText 作答文本
     * @return true 表示学生明确表示不会
     */
    boolean hitAbandonKeyword(String answerText) {
        String trimmed = answerText == null ? "" : answerText.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        for (String keyword : ABANDON_KEYWORDS) {
            if (trimmed.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    // ==========================================================
    // 抽题
    // ==========================================================

    /**
     * 抽下一道题（同时写入 asked 与 currentQid，并把追问次数归零）。
     *
     * <p>抽题规则（按优先级）：</p>
     * <ol>
     *   <li>只要本岗位的题；</li>
     *   <li>排除已经出过的（asked 里的）；</li>
     *   <li>优先 tags 与岗位 focus 有交集的（"考到点上"）；</li>
     *   <li>同优先级里随机取一道（用 ThreadLocalRandom，避免每次都是同样的顺序）。</li>
     * </ol>
     *
     * <p><b>题池抽干怎么办</b>（比如兜底题库里 java-backend 只有 5 道，而一场面试要问 8 道）：
     * 必须还能出一道题，绝不能返回 500 让前端卡死 —— 演示现场"重复一道题"是可接受的，
     * "页面报错"是不可接受的。</p>
     *
     * <p>重复时的选择顺序：<b>先挑被作答次数最少的，平局时挑最早出过的那道</b>。
     * 刚抽干的那一刻，所有题都只答过 1 次，于是正好选中"asked 里最早的那道"（符合任务规格）；
     * 之后再抽就会依次轮到第二早、第三早……
     * 这样处理的好处：如果死活盯着"最早那道"重复，第 6、7、8 题会连着三次问同一道题，
     * 演示看起来像卡住了；按"答得最少优先"轮转，学生的体验就正常多了。</p>
     *
     * @param session 会话（本方法会修改 asked / currentQid / followUpCount）
     * @return 抽到的题目
     */
    public Question pickQuestion(Session session) {
        List<Question> pool = questionBankService.byPosition(session.getPositionId());
        if (pool.isEmpty()) {
            // 连本岗位的题都没有，说明题库坏了；这是真正的服务端问题，交给兜底异常处理器转 500
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL",
                    "题库中没有该岗位的题目，请联系管理员检查题库文件");
        }

        List<Question> notAsked = new ArrayList<>();
        for (Question question : pool) {
            if (!session.getAsked().contains(question.id())) {
                notAsked.add(question);
            }
        }

        if (notAsked.isEmpty()) {
            // 题池抽干：按"被作答次数最少"轮转重复，不重复记入 asked（保证 asked 里都是不重复的 id）
            Question repeated = pickLeastAnswered(session, pool);
            session.setCurrentQid(repeated.id());
            session.setFollowUpCount(0);
            log.warn("会话 {} 的题池已抽干（本岗位共 {} 题），重复使用题目 {}",
                    session.getId(), pool.size(), repeated.id());
            return repeated;
        }

        List<Question> preferred = new ArrayList<>();
        Set<String> focus = focusOf(session.getPositionId());
        for (Question question : notAsked) {
            if (matchesFocus(question, focus)) {
                preferred.add(question);
            }
        }
        List<Question> candidates = preferred.isEmpty() ? notAsked : preferred;
        Question picked = candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));

        session.getAsked().add(picked.id());
        session.setCurrentQid(picked.id());
        session.setFollowUpCount(0);
        log.info("会话 {} 抽题 {}（候选 {} 道，其中命中 focus {} 道）",
                session.getId(), picked.id(), notAsked.size(), preferred.size());
        return picked;
    }

    /**
     * 题池抽干后，挑一道"被作答次数最少"的题重复问。
     *
     * <p>为什么用"作答次数"当依据而不额外加一个游标字段：会话结构是四个人共用的契约，
     * 随便加字段会让 T-A-05 的报告生成对不上；而"每道题被答过几次"完全可以从现有
     * {@code answers} 列表里统计出来，不需要任何新状态。</p>
     *
     * @param session 会话
     * @param pool    本岗位全部题目
     * @return 被选中的题目
     */
    private Question pickLeastAnswered(Session session, List<Question> pool) {
        if (session.getAsked().isEmpty()) {
            // 理论上不会发生（第一次抽题时 asked 一定是空的，走不到这个分支），兜底用题池第一道
            return pool.get(0);
        }

        Map<String, Integer> answeredTimes = new HashMap<>();
        for (AnswerRecord record : session.getAnswers()) {
            answeredTimes.merge(record.getQid(), 1, Integer::sum);
        }

        Question best = null;
        int bestTimes = Integer.MAX_VALUE;
        // 按 asked 的顺序遍历 → 次数相同时自然保留"最早出过的那道"
        for (String qid : session.getAsked()) {
            Question candidate = questionBankService.findById(qid).orElse(null);
            if (candidate == null) {
                continue;
            }
            int times = answeredTimes.getOrDefault(qid, 0);
            if (times < bestTimes) {
                bestTimes = times;
                best = candidate;
            }
        }
        return best == null ? pool.get(0) : best;
    }

    // ==========================================================
    // 模型层：追问判断
    // ==========================================================

    /**
     * 收集「本题此前已经问过的追问」，塞进追问 prompt，让模型避开重复。
     *
     * <p>为什么需要它：早先 prompt 里只给了「追问次数」，模型每次看到的输入几乎一样，
     * 于是第 2、3 轮经常给出<b>逐字相同</b>的追问 —— 实测出现过连续两次一模一样的问题，
     * 学生体感就是「系统在复读」。把历史追问显式喂进去，并在 prompt 里写死「不许重复」，
     * 才能压住这个行为。</p>
     *
     * @param session 会话
     * @param qid     当前题目 id（只看这道题自己的追问历史）
     * @return 用「；」拼接的历史追问；没有时给一句占位说明
     */
    private String previousFollowUps(Session session, String qid) {
        List<String> asked = new ArrayList<>();
        for (AnswerRecord record : session.getAnswers()) {
            if (qid != null && qid.equals(record.getQid())) {
                for (String followUp : record.getFollowUps()) {
                    if (followUp != null && !followUp.isBlank()) {
                        asked.add(followUp.trim());
                    }
                }
            }
        }
        return asked.isEmpty() ? "（还没有追问过）" : String.join("；", asked);
    }

    /**
     * 调模型判断是否需要追问（decider 的生产实现）。
     *
     * @param session    会话（用来取岗位、追问次数）
     * @param question   当前题
     * @param answerText 作答文本
     * @return 模型判断结果；任何失败都返回"不追问"的降级结果
     */
    FollowUpDecision modelFollowUp(Session session, Question question, String answerText) {
        String userPrompt = followUpPromptTemplate
                .replace("{{position}}", positionName(session.getPositionId()))
                .replace("{{question}}", question.question())
                .replace("{{follow_up_count}}", String.valueOf(session.getFollowUpCount()))
                .replace("{{previous_follow_ups}}", previousFollowUps(session, question.id()))
                .replace("{{answer}}", answerText);

        String raw;
        try {
            raw = llmService.chat(interviewerPrompt, userPrompt, FOLLOW_UP_TEMPERATURE);
        } catch (RuntimeException llmFailure) {
            // 超时 / Key 失效 / 503 …… 全部降级，保证接口一定 200
            log.warn("追问判断失败（{}），本次降级为下一题", llmFailure.getMessage());
            return FollowUpDecision.degraded();
        }
        return parseFollowUpDecision(raw);
    }

    /**
     * 把模型输出解析成追问决策 —— 这是整个项目最容易崩的一步，所以写得非常宽容。
     *
     * <p>解析策略（层层递进，任一层成功就返回）：</p>
     * <ol>
     *   <li>剥掉 ```json / ``` 代码围栏（模型很爱加）；</li>
     *   <li>截取第一个 { 到最后一个 } 之间的子串（模型爱在前后加"好的，我的判断是："之类）；</li>
     *   <li>用 Jackson 正常解析；</li>
     *   <li>解析失败再用正则捞 "follow_up_text" 字段；</li>
     *   <li>全都失败 → 降级为"下一题 + 固定点评"。</li>
     * </ol>
     *
     * @param raw 模型原始输出
     * @return 追问决策（永不返回 null）
     */
    FollowUpDecision parseFollowUpDecision(String raw) {
        if (raw == null || raw.isBlank()) {
            return FollowUpDecision.degraded();
        }
        String cleaned = stripCodeFence(raw.trim());
        String json = sliceJsonObject(cleaned);

        if (json != null) {
            try {
                JsonNode node = objectMapper.readTree(json);
                boolean shouldFollowUp = node.path("should_follow_up").asBoolean(false);
                String followUpText = node.path("follow_up_text").asText("").trim();
                String feedback = node.path("feedback").asText("").trim();
                if (shouldFollowUp && !followUpText.isEmpty()) {
                    return new FollowUpDecision(true, followUpText, feedback);
                }
                return new FollowUpDecision(false, "", feedback);
            } catch (JsonProcessingException parseException) {
                log.debug("模型输出不是合法 JSON，尝试正则兜底：{}", parseException.getOriginalMessage());
            }
        }

        String followUpText = extractJsonField(cleaned, "follow_up_text");
        if (followUpText != null && !followUpText.isBlank()) {
            String feedback = extractJsonField(cleaned, "feedback");
            return new FollowUpDecision(true, followUpText.trim(), feedback == null ? "" : feedback.trim());
        }

        log.warn("模型输出无法解析为追问 JSON，已降级为下一题。原始输出（前 200 字）：{}", abbreviate(raw, 200));
        return FollowUpDecision.degraded();
    }

    // ==========================================================
    // 响应组装
    // ==========================================================

    /**
     * 按决策组装响应，并同步修改会话状态（追问计数、下一题、结束标记）。
     *
     * @param session  会话（会被修改）
     * @param question 刚刚作答的题目
     * @param decision 决策结果
     * @return 作答响应
     */
    private AnswerResult assembleAnswerResult(Session session, Question question, Decision decision) {
        switch (decision.next()) {
            case NEXT_FOLLOW_UP -> {
                session.setFollowUpCount(session.getFollowUpCount() + 1);
                // 把追问文本记到"刚才这次作答"这条记录的 followUps 里
                AnswerRecord record = lastAnswer(session);
                if (record != null) {
                    record.getFollowUps().add(decision.followUpText());
                }
                QuestionView view = buildQuestionView(session, question, decision.followUpText());
                return new AnswerResult(decision.feedback(), NEXT_FOLLOW_UP, decision.followUpText(), view);
            }
            case NEXT_FINISH -> {
                session.setFinished(true);
                return new AnswerResult(decision.feedback(), NEXT_FINISH, null, null);
            }
            default -> {
                // next_question：换题，追问次数归零
                session.setFollowUpCount(0);
                Question nextQuestion = pickQuestion(session);
                QuestionView view = buildQuestionView(session, nextQuestion, nextQuestion.question());
                return new AnswerResult(decision.feedback(), NEXT_QUESTION, null, view);
            }
        }
    }

    /**
     * 组装题目视图（契约里的 question 对象）。
     *
     * @param session 会话
     * @param question 题目
     * @param text    本题当前要显示的文本（原题或追问）
     * @return 题目视图
     */
    private QuestionView buildQuestionView(Session session, Question question, String text) {
        int round = 1 + session.getFollowUpCount();
        boolean isFollowUp = session.getFollowUpCount() > 0;
        return new QuestionView(
                question.id(),
                text == null || text.isBlank() ? question.question() : text,
                question.category(),
                round,
                isFollowUp,
                currentIndex(session),
                totalQuestions);
    }

    /**
     * 当前是第几题（从 1 开始）：当前题在 asked 里的位置 + 1。
     *
     * @param session 会话
     * @return 题号
     */
    private int currentIndex(Session session) {
        String currentQid = session.getCurrentQid();
        if (currentQid == null) {
            return Math.max(1, session.getAsked().size());
        }
        int position = session.getAsked().indexOf(currentQid);
        return position >= 0 ? position + 1 : Math.max(1, session.getAsked().size());
    }

    /**
     * 取该题当前应该显示的文本：追问过就显示最后那句追问，否则显示原题干。
     *
     * @param session  会话
     * @param question 题目
     * @return 显示文本
     */
    private String currentQuestionText(Session session, Question question) {
        if (session.getFollowUpCount() <= 0) {
            return question.question();
        }
        List<AnswerRecord> answers = session.getAnswers();
        for (int i = answers.size() - 1; i >= 0; i--) {
            AnswerRecord record = answers.get(i);
            if (question.id().equals(record.getQid()) && !record.getFollowUps().isEmpty()) {
                return record.getFollowUps().get(record.getFollowUps().size() - 1);
            }
        }
        return question.question();
    }

    /**
     * @param session 会话
     * @return 最后一条作答记录，没有则 null
     */
    private AnswerRecord lastAnswer(Session session) {
        List<AnswerRecord> answers = session.getAnswers();
        return answers.isEmpty() ? null : answers.get(answers.size() - 1);
    }

    /**
     * 取岗位的考察方向（focus）。
     *
     * @param positionId 岗位 id
     * @return focus 集合，岗位不存在时为空集合
     */
    private Set<String> focusOf(String positionId) {
        return positionService.findById(positionId)
                .map(position -> Set.copyOf(position.focus()))
                .orElse(Set.of());
    }

    /**
     * 题目 tags 是否命中岗位 focus。
     *
     * <p>为什么用"双向包含"而不是精确相等：B 写 tags 时不一定严格照抄 focus 原词
     * （比如写"并发"，而 focus 是"并发与线程池"）。用包含关系能提高召回，
     * 又不会误伤（"JVM" 和 "Java 基础" 互不包含）。</p>
     *
     * @param question 题目
     * @param focus    岗位考察方向
     * @return true 表示命中
     */
    private static boolean matchesFocus(Question question, Set<String> focus) {
        for (String tag : question.tags()) {
            for (String focusItem : focus) {
                if (tag.equals(focusItem) || tag.contains(focusItem) || focusItem.contains(tag)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 取岗位中文名，用于 Prompt 里写"Java 后端开发岗位"。
     *
     * @param positionId 岗位 id
     * @return 岗位名，找不到就退回 id
     */
    private String positionName(String positionId) {
        return positionService.findById(positionId)
                .map(PositionService.Position::name)
                .orElse(positionId == null ? "" : positionId);
    }

    /**
     * 从 classpath 读 Prompt 文件。
     *
     * @param path classpath 路径，例如 /prompts/interviewer.md
     * @return 文件内容；读不到返回 null
     */
    private static String readPrompt(String path) {
        try (InputStream inputStream = InterviewService.class.getResourceAsStream(path)) {
            if (inputStream == null) {
                return null;
            }
            return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException readException) {
            return null;
        }
    }

    /**
     * 剥掉 markdown 代码围栏（```json ... ```）。
     *
     * @param text 原始文本
     * @return 去掉围栏后的文本
     */
    private static String stripCodeFence(String text) {
        String result = text.trim();
        if (result.startsWith("```")) {
            int firstLineEnd = result.indexOf('\n');
            if (firstLineEnd > 0) {
                result = result.substring(firstLineEnd + 1);
            }
            int closing = result.lastIndexOf("```");
            if (closing >= 0) {
                result = result.substring(0, closing);
            }
        }
        return result.trim();
    }

    /**
     * 截取第一个 { 到最后一个 } 之间的子串。
     *
     * @param text 文本
     * @return JSON 子串；找不到返回 null
     */
    private static String sliceJsonObject(String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        return text.substring(start, end + 1);
    }

    /**
     * 用正则从文本里捞一个 JSON 字符串字段的值（JSON 整体解析失败时的最后手段）。
     *
     * @param text  文本
     * @param field 字段名
     * @return 字段值；找不到返回 null
     */
    private static String extractJsonField(String text, String field) {
        Pattern pattern = Pattern.compile("\"" + Pattern.quote(field) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
        Matcher matcher = pattern.matcher(text);
        if (!matcher.find()) {
            return null;
        }
        return matcher.group(1).replace("\\\"", "\"").replace("\\n", "\n");
    }

    /**
     * 字符串兜底：为空就用默认值。
     *
     * @param value        原值
     * @param defaultValue 默认值
     * @return 非空字符串
     */
    private static String orDefault(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }

    /**
     * 日志里截断长文本，避免模型抽风输出几万字把日志刷爆。
     *
     * @param text   原文
     * @param maxLen 最大长度
     * @return 截断后的文本
     */
    private static String abbreviate(String text, int maxLen) {
        String singleLine = text.replaceAll("\\s+", " ");
        return singleLine.length() <= maxLen ? singleLine : singleLine.substring(0, maxLen) + "…";
    }

    /**
     * @return 一场面试的题目总数
     */
    public int getTotalQuestions() {
        return totalQuestions;
    }

    /**
     * @return 面试官人设 Prompt（答辩时想看当前生效的 prompt 可以直接取）
     */
    public String getInterviewerPrompt() {
        return interviewerPrompt;
    }

    /**
     * @return 追问判断 Prompt 模板
     */
    public String getFollowUpPromptTemplate() {
        return followUpPromptTemplate;
    }

    /** Prompt 文件缺失时的兜底人设（保证没文件也能跑通）。 */
    private static final String DEFAULT_INTERVIEWER_PROMPT =
            "你是一位有 10 年经验的中文技术面试官，语气专业克制，一次只问一个问题，不透露任何评分标准。";

    /** Prompt 文件缺失时的兜底追问指令。 */
    private static final String DEFAULT_FOLLOW_UP_PROMPT =
            "岗位：{{position}}\n当前题目：{{question}}\n已追问次数：{{follow_up_count}}\n"
            + "本题已问过的追问：{{previous_follow_ups}}\n学生回答：{{answer}}\n"
            + "不要重复已问过的追问。请只输出 JSON："
            + "{\"should_follow_up\":true,\"follow_up_text\":\"追问\",\"feedback\":\"点评\"}";

    // ==========================================================
    // 内部数据结构（响应体 / 决策结果）
    // ==========================================================

    /**
     * 创建会话响应：{"session_id":"a1b2c3d4","position_id":"java-backend","total_questions":8}
     *
     * @param sessionId      会话 id
     * @param positionId     岗位 id
     * @param totalQuestions 总题数
     */
    @JsonPropertyOrder({"session_id", "position_id", "total_questions"})
    public record CreateSessionResult(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("position_id") String positionId,
            @JsonProperty("total_questions") int totalQuestions) {
    }

    /**
     * 题目视图：契约里的 question 对象。
     *
     * <p>@JsonPropertyOrder 是必要的：{@code is_follow_up} 用了 @JsonProperty 改名，
     * 改名后的属性会被 Jackson 排到末尾，和契约里的字段顺序不一致。
     * 显式指定顺序后，前端看到的 JSON 字段顺序就和文档一字不差，便于同学对契约。</p>
     *
     * @param qid       题目 id
     * @param question  当前要显示的题目文本（可能是追问）
     * @param type      题目类型（= 题库里的 category）
     * @param round     本题（含追问）的作答轮次
     * @param followUp  是否追问（JSON 里叫 is_follow_up）
     * @param index     第几题（从 1 开始）
     * @param total     总题数
     */
    @JsonPropertyOrder({"qid", "question", "type", "round", "is_follow_up", "index", "total"})
    public record QuestionView(
            String qid,
            String question,
            String type,
            int round,
            @JsonProperty("is_follow_up") boolean followUp,
            int index,
            int total) {
    }

    /**
     * 作答响应：{feedback, next, follow_up_text, question}
     *
     * @param feedback     点评
     * @param next         下一步：follow_up / next_question / finish
     * @param followUpText 追问文本（只有 next=follow_up 时有值，其它情况为 null）
     * @param question     下一题或追问的题目视图（next=finish 时为 null）
     */
    @JsonPropertyOrder({"feedback", "next", "follow_up_text", "question"})
    public record AnswerResult(
            String feedback,
            String next,
            @JsonProperty("follow_up_text") String followUpText,
            QuestionView question) {
    }

    /**
     * 决策结果（内部用）。
     *
     * @param next         下一步动作
     * @param abandoned    是否放弃作答
     * @param feedback     点评
     * @param followUpText 追问文本，非追问时为 null
     */
    public record Decision(String next, boolean abandoned, String feedback, String followUpText) {
    }

    /**
     * 追问判断结果（模型层产出，内部用）。
     *
     * @param shouldFollowUp 是否需要追问
     * @param followUpText   追问文本
     * @param feedback       点评
     */
    public record FollowUpDecision(boolean shouldFollowUp, String followUpText, String feedback) {

        /**
         * 降级结果：不追问、走下一题、固定点评。
         *
         * @return 降级决策
         */
        public static FollowUpDecision degraded() {
            return new FollowUpDecision(false, "", DEGRADED_FEEDBACK);
        }
    }

    /**
     * 追问决策器（函数式接口）。
     *
     * <p>为什么抽成接口：这样单元测试可以传一个假实现，
     * 不用真调大模型就能测出"决策层 4 条规则"的行为，测试又快又不花钱。</p>
     */
    @FunctionalInterface
    public interface FollowUpDecider {

        /**
         * 判断是否追问。
         *
         * @param session    会话
         * @param question   当前题
         * @param answerText 作答文本
         * @return 追问决策
         */
        FollowUpDecision decide(Session session, Question question, String answerText);
    }
}
