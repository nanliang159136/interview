package com.group.aiinterviewer.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.group.aiinterviewer.model.AnswerRecord;
import com.group.aiinterviewer.model.FollowUpItem;
import com.group.aiinterviewer.model.QaHistoryItem;
import com.group.aiinterviewer.model.Question;
import com.group.aiinterviewer.model.Reference;
import com.group.aiinterviewer.model.Report;
import com.group.aiinterviewer.model.ReportScores;
import com.group.aiinterviewer.model.Session;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 评分报告生成服务。
 *
 * <p>解决的问题：一场面试结束后要给学生一份"四维评分 + 亮点/不足/建议"的报告。
 * 报告是答辩的展示重点，所以这里的设计原则是<b>「宁可丑，不可崩」</b>：</p>
 *
 * <ol>
 *   <li>先让大模型写一版"有温度"的报告（点评能引用学生原话，可读性最好）；</li>
 *   <li>模型挂了 / 超时 / 返回乱码 → <b>降级成规则版报告</b>（用 key_points 命中率、字数、结构词真的算分），
 *       绝不让报告页空白，也绝不返回 500；</li>
 *   <li>不管模型给什么，最后都要过一遍<b>服务端二次校验</b>：补缺、截断、重算 overall、
 *       校验亮点证据 —— 模型抽风不能污染契约。</li>
 * </ol>
 *
 * <p><b>为什么分数一律不信模型</b>：模型会给出 5.3、0.8、"3.5 分"、缺键、甚至返回字符串数组。
 * 契约要求 1.0~5.0 一位小数且四键齐全，所以服务端是唯一的"真理来源"，
 * 模型的输出只是"建议值"，必须经过 {@link #normalizeReport} 才能出门。</p>
 */
@Service
public class ScoringService {

    private static final Logger log = LoggerFactory.getLogger(ScoringService.class);

    /** 分数下限。 */
    private static final double MIN_SCORE = 1.0;

    /** 分数上限。 */
    private static final double MAX_SCORE = 5.0;

    /** 缺键 / 无法解析时的默认分（契约要求的"补 3.0"）。 */
    private static final double DEFAULT_SCORE = 3.0;

    /** 亮点/不足/建议的最大条数（控制报告页高度，也控制模型输出长度）。 */
    private static final int MAX_LIST_ITEMS = 3;

    /** 亮点证据的最小连续长度：能在学生回答里搜到这么长的原文，才算有依据。 */
    private static final int EVIDENCE_MIN_LENGTH = 6;

    /** 降级时固定追加的最后一条建议 —— 让用户知道这是快速评估，不是最终质量。 */
    private static final String DEGRADED_LAST_SUGGESTION =
            "本次为快速评估（模型点评暂不可用），建议稍后重新生成以获得更详细的点评。";

    /** 一题未答时的亮点文案（契约要求 highlights 至少一条）。 */
    private static final String EMPTY_HIGHLIGHT = "本次未完成作答，暂时无法给出有依据的评价。";

    /** 一题未答时的不足文案。 */
    private static final String EMPTY_WEAKNESS = "整场面试你没有提交任何作答，无法评估技术点。";

    /** 一题未答时的建议文案。 */
    private static final String EMPTY_SUGGESTION = "建议先完整走一遍面试流程（至少认真作答 5 题），再生成报告。";

    /** 系统提示词：评分角色 + 只输出 JSON。细节要求都写在 prompts/scoring.md 里（那是 user 指令）。 */
    private static final String SCORING_SYSTEM_PROMPT =
            "你是一位资深中文技术面试官兼评分专家。你只输出一个 JSON 对象，不输出任何解释性文字。";

    /** 判断"逻辑严谨性"用的结构词：出现越多，说明表达越有条理。 */
    private static final List<String> STRUCTURE_WORDS = List.of(
            "首先", "其次", "再次", "然后", "最后", "因为", "所以", "但是", "而且",
            "例如", "比如", "举个例子", "举例", "总结", "第一", "第二", "第三", "另外");

    /** 从"3.5 分"这类脏字符串里抠数字。 */
    private static final Pattern NUMBER_PATTERN = Pattern.compile("-?\\d+(?:\\.\\d+)?");

    /** 检索词里"学生答案"部分每题的截断长度：答案决定该补哪块知识，但太长会盖住题干。 */
    private static final int QUERY_ANSWER_CHARS = 200;

    /** 检索词总长上限（题干 + 答案拼起来的总量，防止 prompt 里塞进一整篇小作文）。 */
    private static final int QUERY_MAX_CHARS = 1200;

    /** 一次检索最多取几个片段（3 个足够，多了会把 {{references}} 撑爆）。 */
    private static final int RETRIEVAL_TOP_K = 3;

    private final LlmService llmService;
    private final PositionService positionService;
    private final QuestionBankService questionBankService;

    /** RAG 检索器：给 prompt 提供知识库片段，也给 references 做存在性校验。 */
    private final RagService ragService;

    /** 一场面试的总题数（契约固定 8）。 */
    private final int totalQuestions;

    /** 评分指令模板（prompts/scoring.md 内容）。 */
    private final String scoringPromptTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 构造器注入依赖并加载评分 Prompt。
     *
     * @param llmService          大模型出口（报告走 chatForReport：45s / 不重试 / 限长）
     * @param positionService     岗位服务（取岗位中文名与 focus）
     * @param questionBankService 题库（规则打分要用 key_points，Prompt 里也要带评分要点）
     * @param ragService          RAG 检索（给 Prompt 补知识库片段、给 references 做存在性校验）
     * @param totalQuestions      总题数，来自 app.total-questions，默认 8
     */
    public ScoringService(LlmService llmService,
                          PositionService positionService,
                          QuestionBankService questionBankService,
                          RagService ragService,
                          @Value("${app.total-questions:8}") int totalQuestions) {
        this.llmService = llmService;
        this.positionService = positionService;
        this.questionBankService = questionBankService;
        this.ragService = ragService;
        this.totalQuestions = totalQuestions <= 0 ? 8 : totalQuestions;

        String template = readPrompt("/prompts/scoring.md");
        if (template == null) {
            log.warn("未找到 prompts/scoring.md，已改用内置简化版评分指令");
            template = DEFAULT_SCORING_PROMPT;
        }
        this.scoringPromptTemplate = template;
    }

    // ==========================================================
    // 对外唯一入口：生成报告（模型优先，失败降级）
    // ==========================================================

    /**
     * 生成一份报告。本方法是"模型 → 解析 → 二次校验 → 降级"的完整流水线。
     *
     * <p>一题未答时<b>不调用模型</b>：没有素材，模型也只能编，纯属白花钱。</p>
     *
     * @param session 会话（只读，不修改）
     * @return 一定合法的报告对象
     */
    public Report generate(Session session) {
        long startedAt = System.currentTimeMillis();
        String positionName = positionNameOf(session.getPositionId());
        List<QaHistoryItem> qaHistory = buildQaHistory(session);
        long durationSeconds = Math.max(0, (startedAt - session.getCreatedAt()) / 1000);

        if (qaHistory.isEmpty()) {
            log.info("会话 {} 一题未答，生成 empty 报告（不调用模型）", session.getId());
            return buildEmptyReport(session, positionName, durationSeconds);
        }

        String modelRaw = null;
        boolean degraded = false;
        String degradeReason = null;
        try {
            String prompt = renderScoringPrompt(positionName, session.getPositionId(), qaHistory);
            modelRaw = llmService.chatForReport(SCORING_SYSTEM_PROMPT, prompt);
            if (parseJsonLoose(modelRaw) == null) {
                // 模型偶尔会把 JSON 括号写坏。只坏格式时先重试一次，比直接出规则版报告更好；
                // 重试仍失败则交给 normalizeReport 走规则兜底（不会白屏）。
                log.warn("报告模型输出不是合法 JSON，重试一次");
                modelRaw = llmService.chatForReport(SCORING_SYSTEM_PROMPT, prompt);
            }
        } catch (RuntimeException llmFailure) {
            // 超时 / Key 失效 / 503 / 线程中断 …… 全部降级，报告页绝不能空着
            degraded = true;
            degradeReason = llmFailure.getMessage();
        }
        if (degraded) {
            log.warn("报告降级为规则评估：{}", degradeReason);
        }

        Report report = normalizeReport(session, positionName, qaHistory, durationSeconds, modelRaw, degraded);
        log.info("报告生成完成 session={} status={} answered={} overall={} 耗时={}ms 降级={}",
                session.getId(), report.status(), report.answeredCount(), report.overall(),
                System.currentTimeMillis() - startedAt, degraded);
        return report;
    }

    // ==========================================================
    // 服务端二次校验（防模型抽风的最后一道闸）
    // ==========================================================

    /**
     * 把模型输出规范成契约报告 —— <b>本方法不碰网络、不调模型，可以单独单测</b>。
     *
     * <p>修正顺序严格按"先补缺 → 再截断 → 最后算 overall"，顺序错了 overall 会用错值：
     * 如果先按模型给的原始分算平均，再截断越界值，平均分就会基于 5.3 这种非法值算出来。</p>
     *
     * @param session         会话
     * @param positionName    岗位中文名
     * @param qaHistory       问答记录（已按题目聚合）
     * @param durationSeconds 面试时长（秒）
     * @param modelRaw        模型原始输出；降级时为 null
     * @param degraded        调用方是否已判定降级
     * @return 合法的报告对象
     */
    public Report normalizeReport(Session session,
                                  String positionName,
                                  List<QaHistoryItem> qaHistory,
                                  long durationSeconds,
                                  String modelRaw,
                                  boolean degraded) {
        if (qaHistory.isEmpty()) {
            return buildEmptyReport(session, positionName, durationSeconds);
        }

        // 解析模型输出（宽容：剥围栏 + 截 {} 子串）；解析不出来也算降级
        JsonNode root = null;
        boolean useRule = degraded;
        if (!degraded) {
            root = parseJsonLoose(modelRaw);
            if (root == null) {
                useRule = true;
                log.warn("报告降级为规则评估：模型输出不是合法 JSON（前 120 字：{}）", abbreviate(modelRaw, 120));
            }
        }

        // —— 分数：整块非法就规则重算，单键问题就走"补缺 → 截断"
        ReportScores scores;
        JsonNode scoresNode = root == null ? null : root.get("scores");
        if (useRule || scoresNode == null || !scoresNode.isObject()) {
            if (!useRule) {
                log.warn("模型返回的 scores 缺失或不是对象，整块按规则重算");
            }
            scores = computeRuleScores(session.getPositionId(), qaHistory);
        } else {
            scores = readScores(scoresNode);
        }

        // —— overall 一律重算（不信模型）
        Double overall = averageOf(scores);

        // —— 三个文本数组
        List<String> highlights;
        List<String> weaknesses;
        List<String> suggestions;
        if (useRule) {
            highlights = ruleHighlights(qaHistory);
            weaknesses = ruleWeaknesses(qaHistory);
            suggestions = ruleSuggestions(qaHistory);
            suggestions = appendDegradedLine(suggestions);
        } else {
            highlights = limit(readStringList(root, "highlights"), MAX_LIST_ITEMS);
            weaknesses = limit(readStringList(root, "weaknesses"), MAX_LIST_ITEMS);
            suggestions = limit(readStringList(root, "suggestions"), MAX_LIST_ITEMS);

            // 亮点必须能在学生回答里找到原文（≥6 字连续子串），找不到就丢弃
            highlights = filterHighlightsByEvidence(highlights, qaHistory);

            // 模型什么都没给（或全被证据校验刷掉）→ 用规则版补上，保证至少一条
            if (highlights.isEmpty()) {
                highlights = ruleHighlights(qaHistory);
            }
            if (weaknesses.isEmpty()) {
                weaknesses = ruleWeaknesses(qaHistory);
            }
            if (suggestions.isEmpty()) {
                suggestions = ruleSuggestions(qaHistory);
            }
        }

        // —— 文案里不许出现题目编号
        // 模型很爱写「JB-P-008 未回答联合索引字段」「针对 JB-P-002，模拟一次压测」——
        // 这串是数据库内部 ID，评委看到只会困惑。统一换成「第 N 题」（N 是这道题在本场的序号）。
        // 为什么放在这里而不是只写进 prompt：prompt 约束模型并不可靠（同一份 prompt 有时听有时不听），
        // 后处理才是硬保证。prompt 里也加了一句约束，两层一起用。
        highlights = replaceQids(highlights, qaHistory);
        weaknesses = replaceQids(weaknesses, qaHistory);
        suggestions = replaceQids(suggestions, qaHistory);

        // —— 引用：只保留知识库里真实存在的文件（T-A-06 接入 RAG 前恒为空）
        List<Reference> references = filterReferences(root == null ? List.of() : readReferences(root));

        // —— answered_count / total_count / status 全部由服务端决定
        int answeredCount = qaHistory.size();
        boolean anyAbandoned = false;
        for (QaHistoryItem item : qaHistory) {
            if (item.abandoned()) {
                anyAbandoned = true;
                break;
            }
        }
        String status = anyAbandoned ? Report.STATUS_PARTIAL : Report.STATUS_DONE;

        return new Report(
                session.getId(),
                session.getPositionId(),
                positionName,
                durationSeconds,
                answeredCount,
                totalQuestions,
                scores,
                overall,
                highlights,
                weaknesses,
                suggestions,
                references,
                qaHistory,
                status);
    }

    /**
     * 把会话里的作答记录按"题目"聚合成契约的 qa_history。
     *
     * <p>为什么聚合：契约里一条记录按"题目"出，而会话里存的是"一次提交一条"
     * （一道题追问 2 次会有 3 条记录）。合并规则：</p>
     * <ul>
     *   <li>{@code answer} = 学生对原题的首轮回答；</li>
     *   <li>{@code follow_ups} = 每次追问的问题 + 学生对它的回答（{@link FollowUpItem} 对象）。
     *       追问是第 i 条记录上问出去的，它的回答就是同题第 i+1 条记录的 answer；
     *       如果学生没答就直接结束，answer 记空串。追问问题去重，保留第一次出现；</li>
     *   <li>任意一轮放弃就算这道题 abandoned。</li>
     * </ul>
     * <p>这样 answered_count 等于"答过几道题"，与前端进度条的 index/total 口径一致；
     * 报告页也能成对显示"追问 → 回答"。</p>
     *
     * @param session 会话
     * @return 聚合后的问答记录（按首次出现顺序）
     */
    List<QaHistoryItem> buildQaHistory(Session session) {
        Map<String, List<AnswerRecord>> grouped = new LinkedHashMap<>();
        for (AnswerRecord record : session.getAnswers()) {
            if (record == null || record.getQid() == null) {
                continue;
            }
            grouped.computeIfAbsent(record.getQid(), key -> new ArrayList<>()).add(record);
        }

        List<QaHistoryItem> items = new ArrayList<>();
        for (Map.Entry<String, List<AnswerRecord>> entry : grouped.entrySet()) {
            List<AnswerRecord> records = entry.getValue();
            String questionText = records.get(0).getQuestion() == null ? "" : records.get(0).getQuestion();
            String firstAnswer = records.get(0).getAnswer() == null ? "" : records.get(0).getAnswer().trim();

            List<FollowUpItem> followUps = new ArrayList<>();
            Set<String> seenFollowUps = new HashSet<>();
            boolean abandoned = false;
            for (int i = 0; i < records.size(); i++) {
                AnswerRecord record = records.get(i);
                abandoned = abandoned || record.isAbandoned();
                for (String followUp : record.getFollowUps()) {
                    String question = followUp == null ? "" : followUp.trim();
                    if (question.isEmpty() || !seenFollowUps.add(question)) {
                        continue;
                    }
                    String answer = i + 1 < records.size() ? records.get(i + 1).getAnswer() : "";
                    followUps.add(new FollowUpItem(question, answer == null ? "" : answer.trim()));
                }
            }
            items.add(new QaHistoryItem(entry.getKey(), questionText, firstAnswer, followUps, abandoned));
        }
        return items;
    }

    // ==========================================================
    // 规则版报告（模型不可用时的兜底，必须"有真数据"）
    // ==========================================================

    /**
     * 规则打分 —— 不随机、不全给 3.0，每一项都由真实数据算出来。
     *
     * @param positionId 岗位 id（match 要用 focus）
     * @param qaHistory  问答记录
     * @return 四项分数（均已截断到 1.0~5.0 并保留一位小数）
     */
    ReportScores computeRuleScores(String positionId, List<QaHistoryItem> qaHistory) {
        double correctness = mapHitRateToScore(keyPointHitRate(qaHistory));
        double lengthScore = mapAnswerLengthToScore(averageAnswerLength(qaHistory));
        // depth = 字数分 × 0.5 + 内容正确性分 × 0.5：
        // 只看字数会把"抄题注水"判成高深度；和正确性各占一半后，意思是"答得长且答得对，深度才高"。
        // 两个例子：抄题凑 300 字（字数 4.5、正确性 1.5）→ 3.0；精炼答对 50 字（字数 2.2、正确性 4.2）→ 3.2。
        double depth = 0.5 * lengthScore + 0.5 * correctness;
        double logic = mapStructureCountToScore(countStructureMarkers(qaHistory));
        double focusScore = mapHitRateToScore(focusHitRate(positionId, qaHistory));

        // match = 岗位方向命中（0.6）+ 内容正确性（0.4）：
        // 既要"答得对"，也要"答的是这个岗位关心的东西"
        double match = clampAndRound(focusScore * 0.6 + correctness * 0.4);

        return new ReportScores(
                clampAndRound(correctness),
                clampAndRound(depth),
                clampAndRound(logic),
                match);
    }

    /**
     * 计算 key_points 命中率。
     *
     * <p>命中判定统一走 {@link #keyPointHit}（关键词堆与完整句子两种写法都兼容），
     * 学生回答命中一条要点就算一条。为什么宽松：规则版只是兜底，宁可给学生一个偏高一点的分，
     * 也不要因为判分粗糙把"其实答得不错"的学生打成 1 分；模型正常时这条路径根本不会用到。</p>
     *
     * @param qaHistory 问答记录
     * @return 命中率 0~1；没有可判定的要点时返回 0
     */
    private double keyPointHitRate(List<QaHistoryItem> qaHistory) {
        int total = 0;
        int hit = 0;
        for (QaHistoryItem item : qaHistory) {
            Question question = questionBankService.findById(item.qid()).orElse(null);
            if (question == null || question.keyPoints().isEmpty()) {
                continue;
            }
            for (String keyPoint : question.keyPoints()) {
                total++;
                if (keyPointHit(item.fullAnswerText(), keyPoint)) {
                    hit++;
                }
            }
        }
        return total == 0 ? 0.0 : (double) hit / total;
    }

    /**
     * 计算岗位 focus 命中率（整体答的内容是否落在这个岗位关心的方向上）。
     *
     * @param positionId 岗位 id
     * @param qaHistory  问答记录
     * @return 命中率 0~1
     */
    private double focusHitRate(String positionId, List<QaHistoryItem> qaHistory) {
        Set<String> focus = positionService.findById(positionId)
                .map(position -> Set.copyOf(position.focus()))
                .orElse(Set.of());
        if (focus.isEmpty()) {
            return 0.0;
        }
        StringBuilder allAnswers = new StringBuilder();
        for (QaHistoryItem item : qaHistory) {
            allAnswers.append(item.fullAnswerText()).append('\n');
        }
        String text = allAnswers.toString();

        int hit = 0;
        for (String focusItem : focus) {
            if (containsAnyKeyword(text, tokenize(focusItem))) {
                hit++;
            }
        }
        return (double) hit / focus.size();
    }

    /**
     * 平均回答字数（按聚合后的每道题算）。
     *
     * @param qaHistory 问答记录
     * @return 平均字数；全空时 0
     */
    private double averageAnswerLength(List<QaHistoryItem> qaHistory) {
        int total = 0;
        int count = 0;
        for (QaHistoryItem item : qaHistory) {
            String answer = item.fullAnswerText();
            total += answer.length();
            count++;
        }
        return count == 0 ? 0.0 : (double) total / count;
    }

    /**
     * 统计结构词与分点符号出现次数（衡量表达有没有条理）。
     *
     * @param qaHistory 问答记录
     * @return 命中次数
     */
    private int countStructureMarkers(List<QaHistoryItem> qaHistory) {
        int count = 0;
        for (QaHistoryItem item : qaHistory) {
            String answer = item.fullAnswerText();
            for (String word : STRUCTURE_WORDS) {
                count += countOccurrences(answer, word);
            }
            // 分点符号：数字序号 / 短横线 / 圆点
            for (String marker : List.of("1.", "2.", "3.", "-", "•", "①", "②")) {
                count += countOccurrences(answer, marker);
            }
        }
        return count;
    }

    /**
     * 命中率 → 分数（按组长定的区间表）。
     *
     * @param rate 命中率 0~1
     * @return 分数
     */
    private double mapHitRateToScore(double rate) {
        if (rate <= 0.0) {
            return 1.5;
        }
        if (rate < 0.2) {
            return 2.0;
        }
        if (rate < 0.4) {
            return 2.8;
        }
        if (rate < 0.6) {
            return 3.5;
        }
        if (rate < 0.8) {
            return 4.2;
        }
        return 4.8;
    }

    /**
     * 平均字数 → 字数分（按组长定的区间表）。
     *
     * <p>不直接当深度分：它只是 depth 的一半，另一半是内容正确性，见 {@link #computeRuleScores}。</p>
     *
     * @param averageLength 平均字数
     * @return 分数
     */
    private double mapAnswerLengthToScore(double averageLength) {
        if (averageLength < 20) {
            return 1.5;
        }
        if (averageLength < 50) {
            return 2.2;
        }
        if (averageLength < 100) {
            return 3.0;
        }
        if (averageLength < 200) {
            return 3.8;
        }
        return 4.5;
    }

    /**
     * 结构词次数 → 逻辑分：基础 1.5，每命中一次 +0.5，最高 4.5。
     *
     * @param markers 结构词/分点符号命中次数
     * @return 分数
     */
    private double mapStructureCountToScore(int markers) {
        return Math.min(4.5, 1.5 + 0.5 * Math.min(6, markers));
    }

    /**
     * 把文案里的题目编号（如 {@code JB-P-008}）换成「第 N 题」。
     *
     * <p><b>解决什么问题</b>：模型经常在 weakness / suggestion 里直接写题目 id，
     * 例如「JB-P-008 未回答联合索引具体字段及顺序」「针对 JB-P-002，模拟一次压测」。
     * 这串是题库里的内部编号，评委和用户都看不懂，出现在报告里像是没做完的功能。</p>
     *
     * <p><b>为什么用正则兜底而不是只改 prompt</b>：模型对「不要输出编号」这种约束遵守得不稳定，
     * 同一份 prompt 有时听、有时不听。后处理是确定性保证：只要文案里出现编号就一定被替换。</p>
     *
     * <p><b>换成正则不加 {@code \b}</b>：Java 的 {@code \b} 依赖 {@code \w}，
     * 而中文在 Unicode 下也算 {@code \w}，所以「针对JB-P-008」里中英文之间<b>没有</b>词边界，
     * 加了 {@code \b} 反而匹配不到。直接匹配 {@code (JB|FE|TD|DA)-[TPBS]-数字} 更可靠。
     * 四个前缀缺一不可：扩岗位后新岗位题号是 TD（测试开发）/ DA（数据开发），
     * 漏掉任何一个，那个岗位的报告就会把内部编号原样露给学生。</p>
     *
     * <p>查不到对应序号的（模型编造的 id）替换成「这道题」，读起来仍然通顺。</p>
     *
     * @param lines     文案列表（亮点 / 不足 / 建议）
     * @param qaHistory 问答记录，用来建立「编号 → 第几题」的映射
     * @return 替换后的新列表（不修改入参）
     */
    List<String> replaceQids(List<String> lines, List<QaHistoryItem> qaHistory) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        Map<String, Integer> orderOfQid = new LinkedHashMap<>();
        for (int i = 0; i < qaHistory.size(); i++) {
            orderOfQid.put(qaHistory.get(i).qid(), i + 1);
        }

        Pattern qidPattern = Pattern.compile("(JB|FE|TD|DA)-[TPBS]-\\d{3}");
        List<String> cleaned = new ArrayList<>(lines.size());
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            Matcher matcher = qidPattern.matcher(line);
            StringBuilder buffer = new StringBuilder();
            while (matcher.find()) {
                Integer order = orderOfQid.get(matcher.group());
                String replacement = order == null ? "这道题" : "第 " + order + " 题";
                matcher.appendReplacement(buffer, Matcher.quoteReplacement(replacement));
            }
            matcher.appendTail(buffer);
            cleaned.add(buffer.toString());
        }
        return cleaned;
    }

    /**
     * 规则版亮点：<b>只收「命中 ≥1 个要点」的正面事实</b>，绝不把批评写进亮点栏。
     *
     * <p>早先的写法是：整题答偏（命中 0 条）时，也在亮点里写一句
     * "……和本题考察的不是同一个方向"。那明明是批评，却出现在「亮点」栏里，
     * 还会和「不足」栏的"没提到 X"重复，读起来非常奇怪。
     * 现在 0 命中的题直接跳过（不足栏已经会写漏了哪些要点）；
     * 整场都没命中就只给一句中性的完成说明，既不冒充亮点、也不写"方向是对的"。</p>
     *
     * @param qaHistory 问答记录
     * @return 最多 3 条
     */
    private List<String> ruleHighlights(List<QaHistoryItem> qaHistory) {
        List<String> highlights = new ArrayList<>();
        for (QaHistoryItem item : qaHistory) {
            if (item.abandoned() || item.fullAnswerText().length() < 20) {
                continue;
            }
            String highlight = buildRuleHighlight(item);
            if (highlight == null) {
                // 一个要点都没命中 = 答偏了，不属于亮点，交给 ruleWeaknesses 去说
                continue;
            }
            highlights.add(highlight);
            if (highlights.size() >= MAX_LIST_ITEMS) {
                break;
            }
        }
        if (highlights.isEmpty()) {
            highlights.add("你完成了本场面试的作答，至少把每道题都给出了自己的说法。");
        }
        return highlights;
    }

    /**
     * 生成单条规则版亮点：只处理"命中至少一个要点"的题。
     *
     * <p>命中判定用的是 {@link #keyPointHit}，
     * 与 {@link #ruleWeaknesses} / {@link #computeRuleScores} 是同一套口径，
     * 保证三处说法的依据一致。</p>
     *
     * @param item 单条问答记录（answer 已保证非 null 且 ≥20 字）
     * @return 亮点句；这题一个要点都没命中时返回 {@code null}（不是亮点，由调用方跳过）
     */
    private String buildRuleHighlight(QaHistoryItem item) {
        String questionBrief = abbreviate(item.question(), 14);
        String answerBrief = abbreviate(item.fullAnswerText(), 18);

        Question question = questionBankService.findById(item.qid()).orElse(null);
        if (question == null || question.keyPoints().isEmpty()) {
            // 题库里查不到这道题（题被删了/题号对不上）：没有要点可比对，只能给中性描述，不做任何评价
            return "你在「" + questionBrief + "」这题提到了「" + answerBrief + "」，可以在这上面继续展开。";
        }

        List<String> hit = new ArrayList<>();
        for (String keyPoint : question.keyPoints()) {
            if (keyPointHit(item.fullAnswerText(), keyPoint)) {
                hit.add(keyPoint);
            }
        }
        if (hit.isEmpty()) {
            return null;
        }
        return "你在「" + questionBrief + "」这题提到了「" + answerBrief + "」，命中了本题要点："
                + keyPointsBrief(hit, "、") + "。";
    }

    /**
     * 把要点列表压成能塞进一句话的短片段（最多 2 条，每条截断，避免整句太长）。
     *
     * @param keyPoints 要点列表
     * @param separator 连接符（命中用顿号、不命中用斜杠）
     * @return 短片段
     */
    private static String keyPointsBrief(List<String> keyPoints, String separator) {
        List<String> parts = new ArrayList<>();
        for (String keyPoint : keyPoints) {
            parts.add(abbreviate(keyPoint, 12));
            if (parts.size() >= 2) {
                break;
            }
        }
        return String.join(separator, parts);
    }

    /**
     * 规则版不足：指明「哪道题 + 多少字 + 漏了哪个要点」，不写空话。
     *
     * @param qaHistory 问答记录
     * @return 最多 3 条
     */
    private List<String> ruleWeaknesses(List<QaHistoryItem> qaHistory) {
        List<String> weaknesses = new ArrayList<>();

        // ① 放弃作答的题
        for (QaHistoryItem item : qaHistory) {
            if (item.abandoned()) {
                weaknesses.add("「" + abbreviate(item.question(), 14) + "」这题你选择了跳过，真实面试里通常会被继续追问。");
                if (weaknesses.size() >= MAX_LIST_ITEMS) {
                    return weaknesses;
                }
            }
        }

        // ② 回答偏短的题（说清具体字数，比"太短"有说服力）
        for (QaHistoryItem item : qaHistory) {
            if (item.abandoned()) {
                continue;
            }
            int length = item.fullAnswerText().length();
            if (length < 50) {
                weaknesses.add("「" + abbreviate(item.question(), 14) + "」这题你只答了 " + length + " 字，缺少具体实现或例子。");
                if (weaknesses.size() >= MAX_LIST_ITEMS) {
                    return weaknesses;
                }
            }
        }

        // ③ 漏掉的知识要点
        for (QaHistoryItem item : qaHistory) {
            Question question = questionBankService.findById(item.qid()).orElse(null);
            if (question == null || question.keyPoints().isEmpty()) {
                continue;
            }
            List<String> missed = new ArrayList<>();
            for (String keyPoint : question.keyPoints()) {
                if (!keyPointHit(item.fullAnswerText(), keyPoint)) {
                    missed.add(keyPoint);
                }
                if (missed.size() >= 2) {
                    break;
                }
            }
            if (!missed.isEmpty()) {
                weaknesses.add("「" + abbreviate(item.question(), 14) + "」没提到：" + String.join("、", missed) + "。");
                if (weaknesses.size() >= MAX_LIST_ITEMS) {
                    return weaknesses;
                }
            }
        }

        if (weaknesses.isEmpty()) {
            weaknesses.add("整体回答比较到位，但还没有展示出你在这道题之外的知识边界。");
        }
        return weaknesses;
    }

    /**
     * 规则版建议：每条都要说清"练什么、怎么练"。
     *
     * <p>句式按奇偶轮换（见 {@link #buildRuleSuggestion}）：
     * 降级报告一次会出 2 条建议 + 1 条固定说明，如果全是
     * "把「X」准备成能讲 30 秒的回答：概念 → 原理 → 一个具体场景。"这种一模一样的句式，
     * 看起来就像模板机器批量生成的，答辩时也不好讲"这是我们算出来的"。</p>
     *
     * @param qaHistory 问答记录
     * @return 最多 3 条
     */
    private List<String> ruleSuggestions(List<QaHistoryItem> qaHistory) {
        List<String> suggestions = new ArrayList<>();
        int patternIndex = 0;   // 已生成第几条建议，决定用哪种句式

        // 针对漏掉的要点给具体练法
        for (QaHistoryItem item : qaHistory) {
            Question question = questionBankService.findById(item.qid()).orElse(null);
            if (question == null) {
                continue;
            }
            for (String keyPoint : question.keyPoints()) {
                if (!keyPointHit(item.fullAnswerText(), keyPoint)) {
                    suggestions.add(buildRuleSuggestion(keyPoint, patternIndex));
                    patternIndex++;
                    break;
                }
            }
            if (suggestions.size() >= 2) {
                break;
            }
        }

        if (suggestions.size() < 2) {
            suggestions.add("回答时先给结论再展开，并主动补一句边界情况（高并发、大数据量下会怎样）。");
        }
        return suggestions;
    }

    /**
     * 生成一条规则版建议：两种句式按 patternIndex 奇偶轮换，避免整段建议句式雷同。
     *
     * @param keyPoint     缺失的知识要点
     * @param patternIndex 这是第几条建议（0 起）
     * @return 建议句
     */
    private static String buildRuleSuggestion(String keyPoint, int patternIndex) {
        String brief = abbreviate(keyPoint, 16);
        if (patternIndex % 2 == 0) {
            return "把「" + brief + "」准备成能讲 30 秒的回答：概念 → 原理 → 一个具体场景。";
        }
        return "用一道你熟悉的场景讲清「" + brief + "」，先说原理再说边界。";
    }

    /**
     * 降级时在建议末尾追加固定说明（让用户知道这是快速评估）。
     *
     * <p>追加后整体仍控制在 3 条以内：先截到 2 条，再加固定条目，保证固定条目一定在最后。</p>
     *
     * @param suggestions 规则建议
     * @return 新列表
     */
    private List<String> appendDegradedLine(List<String> suggestions) {
        List<String> result = new ArrayList<>(limit(suggestions, MAX_LIST_ITEMS - 1));
        result.add(DEGRADED_LAST_SUGGESTION);
        return result;
    }

    /**
     * 一题未答的报告：分数全 null、overall null、数组都给一条说明，status=empty。
     *
     * @param session         会话
     * @param positionName    岗位中文名
     * @param durationSeconds 面试时长
     * @return empty 报告
     */
    private Report buildEmptyReport(Session session, String positionName, long durationSeconds) {
        return new Report(
                session.getId(),
                session.getPositionId(),
                positionName,
                durationSeconds,
                0,
                totalQuestions,
                new ReportScores(null, null, null, null),
                null,
                List.of(EMPTY_HIGHLIGHT),
                List.of(EMPTY_WEAKNESS),
                List.of(EMPTY_SUGGESTION),
                List.of(),
                List.of(),
                Report.STATUS_EMPTY);
    }

    // ==========================================================
    // 解析与校验小工具
    // ==========================================================

    /**
     * 读模型给的四个分数，逐个走"缺键补 3.0 → 提取数字 → 截断 → 一位小数"。
     *
     * @param scoresNode 模型返回的 scores 对象
     * @return 修好的四维分数
     */
    private ReportScores readScores(JsonNode scoresNode) {
        return new ReportScores(
                clampAndRound(readScoreValue(scoresNode, "correctness")),
                clampAndRound(readScoreValue(scoresNode, "depth")),
                clampAndRound(readScoreValue(scoresNode, "logic")),
                clampAndRound(readScoreValue(scoresNode, "match")));
    }

    /**
     * 读单个分数字段。
     *
     * @param scoresNode scores 对象
     * @param field      字段名
     * @return 数值（未截断），异常一律 3.0
     */
    private double readScoreValue(JsonNode scoresNode, String field) {
        JsonNode node = scoresNode.get(field);
        if (node == null || node.isNull()) {
            log.warn("模型返回的 scores 缺少 {}，按 {} 补齐", field, DEFAULT_SCORE);
            return DEFAULT_SCORE;
        }
        if (node.isNumber()) {
            return node.asDouble();
        }
        if (node.isTextual()) {
            // 模型偶尔会写 "3.5 分" / "3.5/5"，抠出第一个数字
            Matcher matcher = NUMBER_PATTERN.matcher(node.asText(""));
            if (matcher.find()) {
                try {
                    return Double.parseDouble(matcher.group());
                } catch (NumberFormatException ignored) {
                    // 落到下面的默认值
                }
            }
            log.warn("模型返回的 {} 不是数字（{}），按 {} 补齐", field, node.asText(""), DEFAULT_SCORE);
            return DEFAULT_SCORE;
        }
        log.warn("模型返回的 {} 类型不支持，按 {} 补齐", field, DEFAULT_SCORE);
        return DEFAULT_SCORE;
    }

    /**
     * 截断到 [1.0, 5.0] 并四舍五入到一位小数。
     *
     * @param value 原始值
     * @return 合法分数
     */
    private double clampAndRound(double value) {
        double clamped = Math.max(MIN_SCORE, Math.min(MAX_SCORE, value));
        return Math.round(clamped * 10.0) / 10.0;
    }

    /**
     * 计算 overall = 四项平均（一位小数），四项全 null 时返回 null。
     *
     * @param scores 四维分数
     * @return overall
     */
    private Double averageOf(ReportScores scores) {
        if (scores == null || scores.hasNoScore()) {
            return null;
        }
        List<Double> values = new ArrayList<>();
        values.add(scores.correctness());
        values.add(scores.depth());
        values.add(scores.logic());
        values.add(scores.match());

        double sum = 0;
        int count = 0;
        for (Double value : values) {
            if (value != null) {
                sum += value;
                count++;
            }
        }
        return count == 0 ? null : Math.round(sum / count * 10.0) / 10.0;
    }

    /**
     * 读模型给的字符串数组：null / 非数组 → 空列表；非字符串元素 → 过滤掉。
     *
     * @param root  模型输出的根节点
     * @param field 字段名
     * @return 清洗后的列表（永不为 null）
     */
    private List<String> readStringList(JsonNode root, String field) {
        if (root == null) {
            return List.of();
        }
        JsonNode node = root.get(field);
        if (node == null || !node.isArray()) {
            if (node != null && !node.isNull()) {
                log.warn("模型返回的 {} 不是数组，按空数组处理", field);
            }
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isTextual()) {
                // 元素不是字符串（比如嵌套对象）→ 直接丢弃，绝不让它进响应
                continue;
            }
            String text = item.asText("").trim();
            if (!text.isEmpty()) {
                result.add(text);
            }
        }
        return result;
    }

    /**
     * 亮点证据校验：每条亮点必须能在某条学生回答里找到 ≥6 字连续原文，否则丢弃。
     *
     * <p>为什么必须做：评委最可能的当场验证方式就是"你说我提到了 X，那你搜一下"。
     * 如果模型写了一条学生根本没说过的话，报告的可信度立刻归零。
     * 做法是把所有回答切成 6 字滑窗放进集合，再逐条检查亮点是否包含任一窗口。</p>
     *
     * @param highlights 模型给的亮点
     * @param qaHistory  问答记录
     * @return 通过校验的亮点（可能为空，由调用方用规则版补）
     */
    private List<String> filterHighlightsByEvidence(List<String> highlights, List<QaHistoryItem> qaHistory) {
        if (highlights.isEmpty()) {
            return highlights;
        }
        Set<String> answerFragments = new HashSet<>();
        for (QaHistoryItem item : qaHistory) {
            String answer = item.fullAnswerText();
            for (int i = 0; i + EVIDENCE_MIN_LENGTH <= answer.length(); i++) {
                answerFragments.add(answer.substring(i, i + EVIDENCE_MIN_LENGTH));
            }
        }

        List<String> kept = new ArrayList<>();
        for (String highlight : highlights) {
            boolean verified = false;
            for (String fragment : answerFragments) {
                if (highlight.contains(fragment)) {
                    verified = true;
                    break;
                }
            }
            if (verified) {
                kept.add(highlight);
            } else {
                log.warn("丢弃没有原文证据的亮点：{}", abbreviate(highlight, 40));
            }
        }
        return kept;
    }

    /**
     * 读模型给的 references 并转成对象（只做结构转换，存在性校验在 filterReferences）。
     *
     * @param root 模型输出根节点
     * @return 待校验的引用列表
     */
    private List<Reference> readReferences(JsonNode root) {
        JsonNode node = root.get("references");
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<Reference> result = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isObject()) {
                continue;
            }
            String title = item.path("title").asText("").trim();
            String file = item.path("file").asText("").trim();
            if (!file.isEmpty()) {
                result.add(new Reference(title, file));
            }
        }
        return result;
    }

    /**
     * 引用过滤：只保留知识库里<b>真实存在</b>的文件，且同一篇文档只留一条。
     *
     * <p>为什么要校验路径：模型可能编造一个不存在的文件名，甚至输出 {@code ../../etc/passwd}
     * 这种内容。"文件必须真实存在"让编造的引用当场失效，"必须以 knowledge_base/ 开头"
     * 防路径穿越 —— 这两条判断都交给 {@link RagService#referenceExists} 统一做，
     * 因为只有它知道知识库根目录的绝对位置（用 {@code Path.of(file)} 相对工作目录判会失真）。</p>
     *
     * <p>为什么要去重：一场面试里同一个知识点可能命中同一篇文档的两个小节，
     * 模型会把它们当两条引用返回，报告页上就是三条一模一样的文件名，很难看。
     * 同一 {@code file} 只留第一次出现的那条，顺序保持不变。</p>
     *
     * @param candidates 待校验的引用
     * @return 真实存在、去重后的引用
     */
    private List<Reference> filterReferences(List<Reference> candidates) {
        if (candidates.isEmpty()) {
            return List.of();
        }
        List<Reference> kept = new ArrayList<>();
        Set<String> seenFiles = new HashSet<>();
        for (Reference candidate : candidates) {
            if (candidate == null || candidate.file() == null || candidate.file().isBlank()) {
                continue;
            }
            String file = candidate.file().trim();
            if (!ragService.referenceExists(file)) {
                // 不存在的文件、越界路径、知识库未加载 —— 都在这里被拦掉（RagService 内部已打日志）
                continue;
            }
            if (!seenFiles.add(file)) {
                log.debug("引用文件重复，已合并：{}", file);
                continue;
            }
            kept.add(new Reference(candidate.title() == null ? "" : candidate.title().trim(), file));
        }
        return kept;
    }

    /**
     * 宽容解析 JSON：先剥 ``` 代码围栏，再截第一个 { 到最后一个 }。
     *
     * @param raw 模型原始输出
     * @return JSON 根节点；解析失败返回 null
     */
    private JsonNode parseJsonLoose(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim();
        if (text.startsWith("```")) {
            int firstLineEnd = text.indexOf('\n');
            if (firstLineEnd > 0) {
                text = text.substring(firstLineEnd + 1);
            }
            int closing = text.lastIndexOf("```");
            if (closing >= 0) {
                text = text.substring(0, closing);
            }
            text = text.trim();
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            return objectMapper.readTree(text.substring(start, end + 1));
        } catch (JsonProcessingException parseException) {
            log.warn("评分 JSON 解析失败：{}", parseException.getOriginalMessage());
            return null;
        }
    }

    /**
     * 渲染评分指令（把 QA 记录、岗位、要点填进模板）。
     *
     * @param positionName 岗位中文名
     * @param positionId   岗位 id
     * @param qaHistory    问答记录
     * @return 渲染后的 user prompt
     */
    private String renderScoringPrompt(String positionName, String positionId, List<QaHistoryItem> qaHistory) {
        Set<String> focus = positionService.findById(positionId)
                .map(position -> Set.copyOf(position.focus()))
                .orElse(Set.of());

        StringBuilder history = new StringBuilder();
        int index = 1;
        for (QaHistoryItem item : qaHistory) {
            Question question = questionBankService.findById(item.qid()).orElse(null);
            String category = question == null ? "未知类型" : question.category();
            history.append("题").append(index++).append("（").append(item.qid()).append("，")
                    .append(category).append("）：").append(item.question()).append('\n');
            if (question != null && !question.keyPoints().isEmpty()) {
                // 把题库里的判分要点给模型看，打分才有依据（否则模型只能凭感觉）
                history.append("  评分参考要点：").append(String.join(" / ", question.keyPoints())).append('\n');
            }
            history.append("  学生回答：")
                    .append(item.answer() == null || item.answer().isBlank() ? "（未作答）" : item.answer())
                    .append('\n');
            for (FollowUpItem followUp : item.followUps()) {
                history.append("  追问：").append(followUp.question()).append('\n');
                history.append("  追问回答：")
                        .append(followUp.answer() == null || followUp.answer().isBlank()
                                ? "（未作答）" : followUp.answer())
                        .append('\n');
            }
            if (item.abandoned()) {
                history.append("  （本题判定为放弃作答）").append('\n');
            }
            history.append('\n');
        }

        // RAG：用题干 + 学生答案去知识库找 3 个最相关片段，喂给模型当判分参考
        List<RagService.Chunk> retrieved = ragService.retrieve(positionId, buildRetrievalQuery(qaHistory),
                RETRIEVAL_TOP_K);
        if (retrieved.isEmpty()) {
            log.info("RAG 检索：position={} 未命中知识库片段（参数盘为空或知识库缺失），references 应为空数组", positionId);
        } else {
            log.info("RAG 检索：position={} 命中 {} 个片段，Top1={} / {}",
                    positionId, retrieved.size(), retrieved.get(0).file(), retrieved.get(0).section());
        }

        return scoringPromptTemplate
                .replace("{{position}}", positionName)
                .replace("{{focus}}", String.join("、", focus))
                .replace("{{answered_count}}", String.valueOf(qaHistory.size()))
                .replace("{{qa_history}}", history.toString().trim())
                // 「没有片段」的兜底文案由 RagService 统一产出，本类不再自己写死一句
                .replace("{{references}}", ragService.buildPromptBlock(retrieved));
    }

    /**
     * 拼检索词：题干决定"考什么"，学生答案决定"该补哪块知识"，两者都要。
     *
     * <p><b>为什么答案要截到 200 字</b>：答案动辄几百字，拼长了会盖住题干 ——
     * 检索就变成"按学生自己说过的词找资料"，而他答偏的题恰恰找不到本该考的那篇文档。
     * 所以题干全保留、答案只取开头一段，整体再截 1200 字（prompt 容量有限）。
     * 放弃作答的题不拼答案：那种题没有可分析的内容，只会引入噪音词。</p>
     *
     * @param qaHistory 问答记录
     * @return 检索词（永不为 null）
     */
    private static String buildRetrievalQuery(List<QaHistoryItem> qaHistory) {
        StringBuilder query = new StringBuilder();
        for (QaHistoryItem item : qaHistory) {
            if (item.question() != null && !item.question().isBlank()) {
                query.append(item.question()).append(' ');
            }
        }
        for (QaHistoryItem item : qaHistory) {
            if (item.abandoned() || item.fullAnswerText().isBlank()) {
                continue;
            }
            String answer = item.fullAnswerText().trim();
            query.append(answer.length() <= QUERY_ANSWER_CHARS
                    ? answer
                    : answer.substring(0, QUERY_ANSWER_CHARS)).append(' ');
        }
        String text = query.toString().trim();
        return text.length() <= QUERY_MAX_CHARS ? text : text.substring(0, QUERY_MAX_CHARS);
    }

    // ==========================================================
    // 极小的文本工具
    // ==========================================================

    /**
     * 把"并发与线程池"这类短语切成关键词（用与/和/斜杠/空格/顿号分隔）。
     *
     * @param phrase 短语
     * @return 关键词列表（长度 ≥2 的才保留，避免"的""和"这种噪音）
     */
    private static List<String> tokenize(String phrase) {
        if (phrase == null || phrase.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        for (String part : phrase.split("[与和/／、\\s]+")) {
            String token = part.trim();
            if (token.length() >= 2) {
                tokens.add(token);
            }
        }
        if (tokens.isEmpty()) {
            tokens.add(phrase.trim());
        }
        return tokens;
    }

    /**
     * 判断文本里是否出现关键词列表中的任意一个。
     *
     * @param text     待检查文本
     * @param keywords 关键词
     * @return true 表示命中
     */
    private static boolean containsAnyKeyword(String text, List<String> keywords) {
        if (text == null || text.isBlank() || keywords.isEmpty()) {
            return false;
        }
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /** 整句要点在规则兜底里的滑窗长度：连续 4 个字出现在回答里就算提到这条要点。 */
    private static final int KEY_POINT_NGRAM_LENGTH = 4;

    /**
     * 判断学生回答是否命中了某条 key_point（只用于模型不可用时的规则兜底）。
     *
     * <p>兼容两种要点写法：</p>
     * <ul>
     *   <li><b>关键词堆</b>（旧写法，如"线程安全 / 扩容机制"）：按分隔符切词，任意一个词出现就算命中；</li>
     *   <li><b>完整句子</b>（新写法，6~20 字的句子，如"复合索引必须从最左列开始匹配才能用"）：
     *       要求整句一字不差地出现在回答里几乎不可能（学生会换说法），所以改成拿句子的
     *       4 字连续片段去比，回答里出现任意一段就算提到这条要点。</li>
     * </ul>
     *
     * <p>为什么不做得更严格：规则版只是兜底，宁可略松也别把认真作答的人判成 1.5 分；
     * 模型恢复后就走模型评分，不再经过这里。</p>
     *
     * @param answer   学生回答
     * @param keyPoint 一条得分要点
     * @return true 表示命中
     */
    static boolean keyPointHit(String answer, String keyPoint) {
        if (answer == null || answer.isBlank() || keyPoint == null || keyPoint.isBlank()) {
            return false;
        }
        // 旧写法：按分隔符切出的词/短语命中任意一个即可
        if (containsAnyKeyword(answer, tokenize(keyPoint))) {
            return true;
        }
        // 新写法：完整句子按 4 字滑窗比；忽略空白和大小写（"MySQL" 与 "mysql" 算同一个词）
        String normalizedAnswer = normalizeForMatch(answer);
        String normalizedPoint = normalizeForMatch(keyPoint);
        if (normalizedPoint.length() < KEY_POINT_NGRAM_LENGTH) {
            return false;
        }
        for (int start = 0; start + KEY_POINT_NGRAM_LENGTH <= normalizedPoint.length(); start++) {
            if (normalizedAnswer.contains(
                    normalizedPoint.substring(start, start + KEY_POINT_NGRAM_LENGTH))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 规则比对用的归一化：去掉所有空白并统一小写（中文不受影响）。
     *
     * @param text 文本
     * @return 归一化后的文本
     */
    private static String normalizeForMatch(String text) {
        return text.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 统计子串出现次数（不重叠计数）。
     *
     * @param text 文本
     * @param word 子串
     * @return 次数
     */
    private static int countOccurrences(String text, String word) {
        if (text == null || text.isEmpty() || word == null || word.isEmpty()) {
            return 0;
        }
        int count = 0;
        int from = 0;
        while (true) {
            int index = text.indexOf(word, from);
            if (index < 0) {
                return count;
            }
            count++;
            from = index + word.length();
        }
    }

    /**
     * 截断文本用于展示（超出加省略号）。
     *
     * @param text   原文
     * @param maxLen 最大长度
     * @return 截断后的文本
     */
    private static String abbreviate(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        String singleLine = text.replaceAll("\\s+", " ").trim();
        return singleLine.length() <= maxLen ? singleLine : singleLine.substring(0, maxLen) + "…";
    }

    /**
     * 列表截断到最多 n 条。
     *
     * @param list 原列表
     * @param max  最大条数
     * @return 新列表
     */
    private static List<String> limit(List<String> list, int max) {
        if (list == null) {
            return List.of();
        }
        return list.size() <= max ? list : new ArrayList<>(list.subList(0, max));
    }

    /**
     * 取岗位中文名，找不到退回 id。
     *
     * @param positionId 岗位 id
     * @return 岗位名
     */
    private String positionNameOf(String positionId) {
        return positionService.findById(positionId)
                .map(PositionService.Position::name)
                .orElse(positionId == null ? "" : positionId);
    }

    /**
     * 从 classpath 读 Prompt 文件。
     *
     * @param path classpath 路径
     * @return 内容；读不到返回 null
     */
    private static String readPrompt(String path) {
        try (InputStream inputStream = ScoringService.class.getResourceAsStream(path)) {
            if (inputStream == null) {
                return null;
            }
            return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException readException) {
            return null;
        }
    }

    /** scoring.md 缺失时的兜底指令（保证没有资源文件也能跑）。 */
    private static final String DEFAULT_SCORING_PROMPT =
            "岗位：{{position}}\n考察方向：{{focus}}\n共作答 {{answered_count}} 题：\n{{qa_history}}\n"
            + "知识库片段：{{references}}\n"
            + "只输出 JSON：{\"scores\":{\"correctness\":3.0,\"depth\":3.0,\"logic\":3.0,\"match\":3.0},"
            + "\"highlights\":[],\"weaknesses\":[],\"suggestions\":[],\"references\":[]}";

    /**
     * @return 一场面试的总题数
     */
    public int getTotalQuestions() {
        return totalQuestions;
    }
}
