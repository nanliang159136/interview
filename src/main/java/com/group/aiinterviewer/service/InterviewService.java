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
import java.util.function.DoubleSupplier;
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
     * 随机追问闸门：模型判断"可以追问"后，还要掷一次骰子决定这次到底追不追。
     *
     * <p>为什么要有：模型对大多数回答都倾向"可以再追问一句"，实测每题都追满 2 次
     * （一题 3 轮），整场面试非常密、节奏像审问。加闸门后同一道题：</p>
     * <ul>
     *   <li>第 1 次追问：50% 概率放行；</li>
     *   <li>第 2 次追问（前提是第 1 次已放行）：25% 概率放行。</li>
     * </ul>
     * <p>按模型总是想追问来估算，每题平均约 0.625 次追问，8 道题大约 13 轮，
     * 分布大概是「约一半题只答 1 轮、三四道追问 1 次、一两道追满 2 次」。上限仍是 2 次不变。</p>
     */
    private static final double FIRST_FOLLOW_UP_RATE = 0.5;

    /** 同一道题第 2 次追问的放行概率（见 {@link #FIRST_FOLLOW_UP_RATE}）。 */
    private static final double SECOND_FOLLOW_UP_RATE = 0.25;

    /**
     * 同一道题最多几轮作答（首次作答 + 追问轮次）。
     *
     * <p>用来给「总作答次数」封顶：正常情况下面试按「答够 8 道不同的题」结束，
     * 但如果学生每道题都被追问到上限，8 道题最多会产生 24 次作答。
     * 没有这个兜底，理论上限就是无限（模型一直追问就停不下来）。</p>
     */
    private static final int MAX_ROUNDS_PER_QUESTION = 1 + MAX_FOLLOW_UP_COUNT;

    /**
     * 出现这些词，<b>有可能</b>是在表达放弃 —— 但还必须通过 {@link #isAbandon} 的第二道判断。
     *
     * <p>为什么不能裸匹配就判放弃：中文里「不会」是极常见的正常表达。
     * 实测学生答「BFC 元素<b>不会</b>和浮动元素重叠，因此可以清除浮动……」，
     * 一句 70 多字的正经回答，因为里面有「不会」两个字被判定成放弃，
     * 题目被静默换掉、连一句点评都没有。同类误判还有「<b>没做过</b>这个需求，但我理解是……」
     * 「不会阻塞主线程，因为用了异步」。</p>
     */
    private static final List<String> ABANDON_KEYWORDS = List.of(
            "不知道", "不清楚", "不了解", "不熟悉", "不会", "答不上来", "说不出来",
            "没做过", "没接触过", "没学过", "没用过", "忘了", "不记得", "跳过", "换一题");

    /**
     * 把「放弃词」和「语气词」全部剥掉之后，剩下的字数不超过这个值，才算「整句就是在说放弃」。
     *
     * <p>取值 6 的依据（左为剩余内容，都在 6 以内 → 判放弃）：</p>
     * <ul>
     *   <li>「不知道」→ 剩 0 字</li>
     *   <li>「这个我是真的不知道啊」→ 剩 0 字（「这个/我/是/真/的/啊」都是语气词）</li>
     *   <li>「不好意思，这题没学过」→ 剩 0 字</li>
     * </ul>
     * <p>反例（剩余远大于 6 → 不判放弃，交给模型判断）：</p>
     * <ul>
     *   <li>「不会重叠，因为 BFC 是独立渲染区域」→ 剩 10 字以上</li>
     *   <li>「没做过这个功能，但我理解要用消息队列削峰」→ 剩 12 字以上</li>
     * </ul>
     */
    private static final int ABANDON_RESIDUE_MAX = 6;

    /**
     * 判定「整句是不是放弃」时先剥掉的语气词 / 填充词 / 指代词。
     *
     * <p>剥它们的目的是让「这个我是真的不知道啊」和「不知道」在下游看来是同一句话。
     * 注意这里<b>只放不携带任何信息的词</b>：一旦放了「原理」「实现」这类实词，
     * 正经回答的剩余内容就会被误判成空。</p>
     */
    private static final List<String> ABANDON_FILLERS = List.of(
            "这个", "这道", "这题", "那道", "题目", "问题", "知识点", "内容", "方面",
            "我", "也", "真", "的", "是", "确实", "其实", "就", "还", "比较", "有点",
            "一下", "暂时", "目前", "之前", "以前", "抱歉", "不好意思", "对不起",
            "啊", "呀", "吧", "呢", "嗯", "呃", "额", "哦", "噢", "哎", "唉", "了");

    /** 模型没给点评时的兜底文案。 */
    private static final String DEFAULT_FEEDBACK_NEXT_QUESTION = "收到，我们看下一题。";

    /** 追问时模型没给点评的兜底文案。 */
    private static final String DEFAULT_FEEDBACK_FOLLOW_UP = "好，我们再深入一点。";

    /**
     * 本题追问道上限时，塞进 prompt 的「别再提问、请收尾」指令。
     *
     * <p>为什么这段要写得这么硬：模型天然倾向于继续追问，只给一句「这是最后一轮」
     * 它照样会返回 should_follow_up=true。必须在 prompt 里把输出格式也钉死，
     * 并在代码层再压一道（{@code !closingRound} 才允许追问）。</p>
     */
    private static final String CLOSING_ROUND_NOTE = """

            # 本题已到追问上限（请严格遵守）

            本题已经追问 2 次，**这是最后一轮，系统不会再有下一轮**。所以这一次不要再提问：

            - `should_follow_up` 必须是 `false`，`follow_up_text` 必须是空字符串 `""`。
            - `feedback` 要**针对学生这次回答里的具体内容**说一句收尾话，说得像面试官松了一口气那样自然，
              然后顺一句过渡到下一题。例如：
              - 「BFC 的触发条件你说清楚了，这块就到这儿，我们看下一题。」
              - 「读扩散和写扩散你都提到了，我记下了，换一道。」
            - **禁止**写不看回答的套话，例如「这道题我们先聊到这儿」「你刚才说的我记下来了」
              「报告里会有具体评价」。这类话学生一眼就看出来没在听。
            """;

    /**
     * 随机追问闸门未放行时，塞进 prompt 的「本轮不追问」指令。
     *
     * <p>为什么要有这段：模型原本打算追问时，feedback 会写「你提到了 X，但没说 Y」这种
     * 半句话点评；闸门不放行却把这句话原样显示、然后直接换下一题，学生看到的就是
     * 「指出不足却不管你」的断头话。本轮不追问时让模型改写成完整收尾点评，从源头避免。</p>
     */
    private static final String NO_FOLLOW_UP_NOTE = """

            # 本轮不追问（请严格遵守）

            本轮系统不会追问，这句点评之后直接进入下一题。所以：

            - `should_follow_up` 必须是 `false`，`follow_up_text` 必须是空字符串 `""`。
            - `feedback` 给一句**完整、能独立收尾**的点评：可以点出这次答得好的地方，也可以中性地收个尾；
              **不要写「但没说清 / 没展开 / 缺少什么」这类指出不足、需要追问才能接住的话**——
              本轮不会追问，只提不足就换题会让人觉得话题被硬生生掐断。
            - 不要写不看回答的套话（如「收到，看下一题」），要提到这次回答里的具体内容。
            """;

    /** 下一题过渡点评里出现这些措辞，说明是「指出不足但不再追问」的断头话，要换成中性过渡。 */
    private static final List<String> OPEN_CRITIQUE_CUES = List.of(
            "但没", "却没", "不过没", "但未", "但尚未", "但缺", "但漏",
            "没提到", "没有提到", "没说", "没讲", "没展开", "缺少", "漏了");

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
     * 随机数源（返回 [0,1)，默认用线程本地的 {@link ThreadLocalRandom}）。
     *
     * <p>包内可见是为了让单测替换成固定值（例如 {@code () -> 0.0} 表示闸门永远放行），
     * 否则「追问 / 不追问」的断言会随机变红。生产代码不要改它。</p>
     */
    DoubleSupplier randomRoll = () -> ThreadLocalRandom.current().nextDouble();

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
            // 不再写死两个岗位名：岗位会扩，文案跟着 positionService 走
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                    "不支持的岗位 position_id：" + normalized + "，当前支持："
                            + supportedPositionIds());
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

            // ⚠️ 这里**不能**写成 this::modelFollowUp。
            // 方法引用绑定的是接口的单抽象方法（3 参数版本），于是 decide() 里传下来的
            // closing 标记会走进接口的 default 方法、被静默丢掉 —— 结果就是"追问上限"
            // 那一刻模型仍然被当成普通轮次调用，收尾指令根本没进 prompt，点评还是老样子。
            // 这个坑实测踩过一次（E2E 抓 prompt 才发现），所以改成显式实现两个重载。
            Decision decision = decide(session, answeredQuestion, safeAnswer, modelDecider());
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

        // —— 步骤 3：整句就是在说「不知道 / 不会 / 没做过 / 跳过」→ 换题并记 abandoned
        if (isAbandon(answerText)) {
            log.info("规则命中：abandon，跳过模型（回答：{}）", abbreviate(answerText, 40));
            record.setAbandoned(true);
            record.setFeedback(buildAbandonFeedback(question));
            return new Decision(NEXT_QUESTION, true, record.getFeedback(), null);
        }

        // —— 步骤 4：本题追问次数已到上限
        // 这里不再自己拼一句套话就换题。早先的实现是直接返回固定文案
        // 「这道题我们先聊到这儿」，学生刚认真答完第三轮，却收到一句完全不看他回答的话，
        // 体感就是「被系统敷衍了」。现在仍然把回答交给模型，只是要求它<b>别再提问</b>、
        // 改成针对这次回答说一句收尾，再自然过渡到下一题。
        boolean closingRound = session.getFollowUpCount() >= MAX_FOLLOW_UP_COUNT;
        if (closingRound) {
            log.info("规则命中：follow_up_limit，改为请模型收尾（不再追问）");
        }

        // 随机追问闸门提前到调模型之前：先决定本轮是否允许追问，再让模型按对应口径写点评。
        // 如果像早先那样等模型想追问后再掷骰子拒绝，模型写的点评会是一句「但没说 Y」，
        // 却被直接拿去换下一题——学生看到的就是"指出不足却不追问"的断头话。
        boolean followUpAllowed = !closingRound && allowFollowUpByChance(session.getFollowUpCount());
        if (!closingRound && !followUpAllowed) {
            log.info("随机追问闸门未放行（follow_up_count={}），本轮不追问、只给收尾点评后下一题",
                    session.getFollowUpCount());
        }

        // —— 步骤 5：交给模型判断（任何异常都降级，绝不让异常冒泡出接口）
        FollowUpDecision modelDecision;
        boolean modelDegraded = false;
        try {
            modelDecision = decider.decide(session, question, answerText, closingRound, followUpAllowed);
        } catch (RuntimeException unexpected) {
            log.warn("追问判断调用模型失败，已降级为下一题：{}", unexpected.getMessage());
            modelDecision = FollowUpDecision.degraded();
            modelDegraded = true;
        }
        if (modelDecision == null) {
            modelDecision = FollowUpDecision.degraded();
            modelDegraded = true;
        }
        if (modelDecision.fallback()) {
            modelDegraded = true;
        }

        // closingRound 时即使模型坚持要追问，也按规则压回下一题（追问次数是硬上限）
        if (followUpAllowed && modelDecision.shouldFollowUp() && !modelDecision.followUpText().isBlank()) {
            String feedback = orDefault(modelDecision.feedback(), DEFAULT_FEEDBACK_FOLLOW_UP);
            record.setFeedback(feedback);
            return new Decision(NEXT_FOLLOW_UP, false, feedback, modelDecision.followUpText().trim());
        }

        String feedback = orDefault(modelDecision.feedback(), DEFAULT_FEEDBACK_NEXT_QUESTION);
        // 保底：模型没遵守「本轮不追问」仍要追问，或者点评里留着「但没说…」这类断头话时，
        // 统一换成中性过渡，避免"提了不足却直接换题"。
        if (looksLikeOpenCritique(feedback)
                || (!closingRound && !followUpAllowed && modelDecision.shouldFollowUp())) {
            feedback = DEFAULT_FEEDBACK_NEXT_QUESTION;
        }
        record.setFeedback(feedback);
        return new Decision(NEXT_QUESTION, false, feedback, null, modelDegraded);
    }

    /**
     * 随机追问闸门：本次是否允许追问（模型已经判断需要追问的前提下）。
     *
     * <p>同一道题第 1 次追问放行概率 {@value #FIRST_FOLLOW_UP_RATE}，
     * 第 2 次 {@value #SECOND_FOLLOW_UP_RATE}；到上限后走 closingRound，不会到这里。</p>
     *
     * @param followUpCount 本题此前已经追问的次数（0 = 首次追问机会，1 = 第二次）
     * @return true = 放行；false = 本次不追问，直接下一题
     */
    boolean allowFollowUpByChance(int followUpCount) {
        double rate = followUpCount <= 0 ? FIRST_FOLLOW_UP_RATE : SECOND_FOLLOW_UP_RATE;
        return randomRoll.getAsDouble() < rate;
    }

    /**
     * 学生整句说“不知道 / 不会 / 跳过”时的收尾点评：先给一句可操作的引导，再换题。
     *
     * <p>为什么不再只说“看到这道题你没有展开，我们换一道继续”：那样等于把题扔掉什么也没教。
     * 现在从本题第一个要点里拆出一个方向，告诉学生“可以从哪儿想”，再换下一题
     * （放弃判定、题数配额和评分标记都保持不变）。</p>
     *
     * @param question 当前题（可能为空）
     * @return 非空中文点评
     */
    private static String buildAbandonFeedback(Question question) {
        if (question != null && question.keyPoints() != null && !question.keyPoints().isEmpty()) {
            String hint = abbreviate(question.keyPoints().get(0), 16);
            return "没关系，这题可以从「" + hint + "」这个方向想一想。我们换一道题继续。";
        }
        return "没关系，先抓住题目里的关键词说出你的理解就可以。我们换一道题继续。";
    }

    /**
     * 判断点评是不是「指出不足、等追问来接」的断头话。
     *
     * <p>本轮不追问时这种点评不能原样展示，会被换成中性过渡。</p>
     *
     * @param feedback 模型点评
     * @return true = 含有「但没 / 没提到 / 缺少」这类措辞
     */
    private static boolean looksLikeOpenCritique(String feedback) {
        if (feedback == null || feedback.isBlank()) {
            return false;
        }
        for (String cue : OPEN_CRITIQUE_CUES) {
            if (feedback.contains(cue)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 当前支持的岗位 id，逗号拼接，用于报错文案。
     *
     * @return 形如 {@code java-backend、web-frontend、qa-test、data-dev}
     */
    private String supportedPositionIds() {
        return positionService.listAll().positions().stream()
                .map(PositionService.Position::id)
                .collect(java.util.stream.Collectors.joining("、"));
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
     * 判断这次作答是不是「整句都在说放弃」。
     *
     * <p><b>不再限制回答字数。</b>学生答四个字（「线程安全」）也照样走正常流程 ——
     * 交给模型判断追问与否，系统不替学生决定「你没说够所以换题」。</p>
     *
     * <p>判定分两道关，<b>必须同时通过</b>：</p>
     * <ol>
     *   <li><b>含放弃词</b>：回答里至少出现一个 {@link #ABANDON_KEYWORDS} 里的词；</li>
     *   <li><b>剥完就空了</b>：把放弃词、语气词、标点全部剥掉后，剩下的内容不超过
     *       {@link #ABANDON_RESIDUE_MAX} 个字。</li>
     * </ol>
     *
     * <p>为什么要有第二道关 —— 这是线上实测踩出来的坑：</p>
     * <table border="1">
     *   <caption>同一个「不会」，两种结论</caption>
     *   <tr><th>学生实际回答</th><th>该判放弃吗</th><th>为什么</th></tr>
     *   <tr>
     *     <td>不会</td><td>是</td><td>整句就是放弃</td>
     *   </tr>
     *   <tr>
     *     <td>BFC 元素<b>不会</b>和浮动元素重叠，因此可以实现左侧浮动</td>
     *     <td><b>否</b></td><td>剥掉「不会」还剩十几个字，是一句正经回答</td>
     *   </tr>
     * </table>
     *
     * <p>早先只做第一道关（裸 {@code contains}），上面第二种回答会被判成放弃：
     * 题目被静默换掉、连点评都没有，报告还被记成 partial —— 这就是「莫名其妙触发下一题」的根因。</p>
     *
     * @param answerText 作答文本
     * @return true 表示学生整句都在表达不会 / 跳过
     */
    boolean isAbandon(String answerText) {
        String compact = compactAnswer(answerText);
        if (compact.isEmpty()) {
            return false;
        }
        if (!containsAbandonKeyword(compact)) {
            return false;
        }
        return residueAfterAbandon(compact).length() <= ABANDON_RESIDUE_MAX;
    }

    /**
     * 去掉空白、标点和符号，只留下文字 —— 让「不知道。」和「不知道」等价。
     *
     * @param answerText 作答文本
     * @return 压缩后的文本（null 视为空串）
     */
    String compactAnswer(String answerText) {
        if (answerText == null) {
            return "";
        }
        // 文字类保留（字母/数字/汉字），其余（空格、标点在 Unicode 里属于 P/S 类）全删
        return answerText.replaceAll("[\\p{P}\\p{S}\\s\\u3000]+", "");
    }

    /**
     * 回答里是否出现放弃词。
     *
     * @param compact 已压缩的作答文本
     * @return true 表示含有放弃词
     */
    boolean containsAbandonKeyword(String compact) {
        for (String keyword : ABANDON_KEYWORDS) {
            if (compact.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 剥掉放弃词和语气词后剩下的内容 —— 剩下的越少，越说明整句就是在说放弃。
     *
     * @param compact 已压缩的作答文本
     * @return 剩余文本
     */
    String residueAfterAbandon(String compact) {
        String residue = compact;
        for (String keyword : ABANDON_KEYWORDS) {
            residue = residue.replace(keyword, "");
        }
        for (String filler : ABANDON_FILLERS) {
            residue = residue.replace(filler, "");
        }
        return residue;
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
     * 生产环境用的决策器（把 {@code modelFollowUp} 的两个重载都接上）。
     *
     * <p>为什么不用 {@code this::modelFollowUp}：方法引用会绑定到接口的<b>单抽象方法</b>
     * （3 参数版本），{@code decide()} 传下来的 closing 标记因此走进 default 实现被丢掉，
     * 「追问上限」那一轮模型拿到的还是普通 prompt，收尾指令没进得去。改成匿名类把
     * 4 参数版本也实现掉，closing 才真正传得到 prompt 里。</p>
     *
     * @return 决策器（无状态，可反复使用）
     */
    FollowUpDecider modelDecider() {
        return new FollowUpDecider() {
            @Override
            public FollowUpDecision decide(Session session, Question question, String answerText) {
                return modelFollowUp(session, question, answerText, false);
            }

            @Override
            public FollowUpDecision decide(Session session, Question question, String answerText,
                                           boolean closing) {
                return modelFollowUp(session, question, answerText, closing, !closing);
            }

            @Override
            public FollowUpDecision decide(Session session, Question question, String answerText,
                                           boolean closing, boolean followUpAllowed) {
                return modelFollowUp(session, question, answerText, closing, followUpAllowed);
            }
        };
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
        return modelFollowUp(session, question, answerText, false);
    }

    /**
     * 调模型判断是否需要追问（带「本题已到追问上限」标记）。
     *
     * <p>closing=true 时把 prompt 里的 {@code {{closing_note}}} 换成一整段"别再提问、请收尾"的指令，
     * 让模型针对这次回答给一句具体点评，而不是由系统套一句固定文案。</p>
     *
     * @param session    会话
     * @param question   当前题
     * @param answerText 作答文本
     * @param closing    本题是否已到追问上限
     * @return 模型判断结果；任何失败都返回"不追问"的降级结果
     */
    FollowUpDecision modelFollowUp(Session session, Question question, String answerText, boolean closing) {
        return modelFollowUp(session, question, answerText, closing, !closing);
    }

    /**
     * 调模型判断是否需要追问（带「追问上限 / 本轮是否允许追问」标记）。
     *
     * @param session         会话
     * @param question        当前题
     * @param answerText      作答文本
     * @param closing         本题是否已到追问上限
     * @param followUpAllowed 本轮随机闸门是否允许追问（false 时让模型写收尾点评，不再提不足等追问）
     * @return 模型判断结果；任何失败都返回"不追问"的降级结果
     */
    FollowUpDecision modelFollowUp(Session session, Question question, String answerText,
                                   boolean closing, boolean followUpAllowed) {
        String note = closing ? CLOSING_ROUND_NOTE : (followUpAllowed ? "" : NO_FOLLOW_UP_NOTE);
        String userPrompt = followUpPromptTemplate
                .replace("{{position}}", positionName(session.getPositionId()))
                .replace("{{question}}", question.question())
                .replace("{{follow_up_count}}", String.valueOf(session.getFollowUpCount()))
                .replace("{{previous_follow_ups}}", previousFollowUps(session, question.id()))
                .replace("{{answer}}", answerText)
                .replace("{{closing_note}}", note);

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
                return new AnswerResult(decision.feedback(), NEXT_FOLLOW_UP, decision.followUpText(), view,
                        decision.degraded());
            }
            case NEXT_FINISH -> {
                session.setFinished(true);
                return new AnswerResult(decision.feedback(), NEXT_FINISH, null, null, decision.degraded());
            }
            default -> {
                // next_question：换题，追问次数归零
                session.setFollowUpCount(0);
                Question nextQuestion = pickQuestion(session);
                QuestionView view = buildQuestionView(session, nextQuestion, nextQuestion.question());
                return new AnswerResult(decision.feedback(), NEXT_QUESTION, null, view, decision.degraded());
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
                totalQuestions,
                session.isFinished());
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
    @JsonPropertyOrder({"qid", "question", "type", "round", "is_follow_up", "index", "total", "finished"})
    public record QuestionView(
            String qid,
            String question,
            String type,
            int round,
            @JsonProperty("is_follow_up") boolean followUp,
            int index,
            int total,
            boolean finished) {

        /** 兼容原本的 7 参构造：默认会话未结束。 */
        public QuestionView(String qid, String question, String type, int round,
                            boolean followUp, int index, int total) {
            this(qid, question, type, round, followUp, index, total, false);
        }
    }

    /**
     * 作答响应：{feedback, next, follow_up_text, question, degraded}
     *
     * @param feedback     点评
     * @param next         下一步：follow_up / next_question / finish
     * @param followUpText 追问文本（只有 next=follow_up 时有值，其它情况为 null）
     * @param question     下一题或追问的题目视图（next=finish 时为 null）
     * @param degraded     本次点评是否因模型超时/不可用而走兜底（前端据此给重试/刷新提示）
     */
    @JsonPropertyOrder({"feedback", "next", "follow_up_text", "question", "degraded"})
    public record AnswerResult(
            String feedback,
            String next,
            @JsonProperty("follow_up_text") String followUpText,
            QuestionView question,
            boolean degraded) {

        /** 兼容原本的 4 参构造：默认不是降级结果。 */
        public AnswerResult(String feedback, String next, String followUpText, QuestionView question) {
            this(feedback, next, followUpText, question, false);
        }
    }

    /**
     * 决策结果（内部用）。
     *
     * @param next         下一步动作
     * @param abandoned    是否放弃作答
     * @param feedback     点评
     * @param followUpText 追问文本，非追问时为 null
     * @param degraded     是否因模型调用失败/输出不可解析而走兜底
     */
    public record Decision(String next, boolean abandoned, String feedback, String followUpText,
                           boolean degraded) {

        /** 兼容原本的 4 参构造：默认不是降级结果。 */
        public Decision(String next, boolean abandoned, String feedback, String followUpText) {
            this(next, abandoned, feedback, followUpText, false);
        }
    }

    /**
     * 追问判断结果（模型层产出，内部用）。
     *
     * @param shouldFollowUp 是否需要追问
     * @param followUpText   追问文本
     * @param feedback       点评
     * @param fallback       是否因模型调用失败/输出不可解析而走兜底
     */
    public record FollowUpDecision(boolean shouldFollowUp, String followUpText, String feedback,
                                   boolean fallback) {

        /** 兼容原本的 3 参构造：默认不是降级结果。 */
        public FollowUpDecision(boolean shouldFollowUp, String followUpText, String feedback) {
            this(shouldFollowUp, followUpText, feedback, false);
        }

        /**
         * 降级结果：不追问、走下一题、固定点评。
         *
         * @return 降级决策
         */
        public static FollowUpDecision degraded() {
            return new FollowUpDecision(false, "", DEGRADED_FEEDBACK, true);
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

        /**
         * 带「本题是否已到追问上限」标记的版本。
         *
         * <p>为什么加这个标记：到上限时不能直接甩一句套话换题，否则学生认真答完第三轮
         * 却收到一句完全没看他回答的话，体感极差。带上标记后，模型可以改成「只点评、不再提问」，
         * 过渡就自然了。</p>
         *
         * <p>默认实现<b>故意忽略</b>这个标记：这样测试里的 lambda 桩不用改签名，
         * 也保证任何自定义实现不会因为漏实现新方法而编译不过。</p>
         *
         * @param session    会话
         * @param question   当前题
         * @param answerText 作答文本
         * @param closing    本题是否已到追问上限（true 表示这次不要再提问）
         * @return 追问决策
         */
        default FollowUpDecision decide(Session session, Question question, String answerText, boolean closing) {
            return decide(session, question, answerText);
        }

        /**
         * 同时带「追问上限」与「随机闸门是否允许追问」的版本。
         *
         * <p>默认实现故意忽略这两个标记，直接退回 4 参 / 3 参版本，
         * 测试里的 lambda 桩不用改签名；生产实现会按标记把对应指令写进 prompt。</p>
         *
         * @param session         会话
         * @param question        当前题
         * @param answerText      作答文本
         * @param closing         本题是否已到追问上限
         * @param followUpAllowed 本轮随机闸门是否允许追问
         * @return 追问决策
         */
        default FollowUpDecision decide(Session session, Question question, String answerText,
                                        boolean closing, boolean followUpAllowed) {
            return decide(session, question, answerText, closing);
        }
    }
}
