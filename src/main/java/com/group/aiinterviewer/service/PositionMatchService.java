package com.group.aiinterviewer.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.group.aiinterviewer.common.ApiException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 简历匹配服务：把一段简历/自我介绍文字，判断成更适合哪个岗位。
 *
 * <p><b>属于赛题哪一条</b>：赛题「五、技术要求」要求"岗位针对性"，第八节又鼓励自主拓展。
 * 这个接口让"还没想好面哪个岗位"的学生先做个判断，再进入对应岗位的面试 ——
 * 和首页手动选岗走的是同一条路（拿到 {@code position_id} 后调 {@code POST /api/session}）。</p>
 *
 * <p><b>关键设计：绝不因为模型挂掉而报 500。</b>模型不可用、返回格式坏掉、甚至返回了
 * 不存在的岗位 id，都会退回关键词匹配。理由和追问判断一样 ——
 * 学生正在用，一个 500 会让整个页面白屏；给个八成准的推荐远好过报错。</p>
 */
@Service
public class PositionMatchService {

    private static final Logger log = LoggerFactory.getLogger(PositionMatchService.class);

    /** 简历文本上限：与作答上限同一量级，主要是防止粘贴整篇文章把 prompt 撑爆。 */
    private static final int MAX_RESUME_LENGTH = 2000;

    /** 推荐是分类任务，温度压低让结果稳定（同一份简历不该给出反复变化的结论）。 */
    private static final double MATCH_TEMPERATURE = 0.2;

    /** 模型没给置信度时用这个值。 */
    private static final double DEFAULT_CONFIDENCE = 0.75;

    /** 降级判断的置信度：比模型低，如实反映"这只是关键词猜的"。 */
    private static final double FALLBACK_CONFIDENCE = 0.5;

    /** 判定"不合适"时返回的岗位名 —— 前端会把它显示在"推荐岗位"那一行。 */
    private static final String NOT_MATCHED_NAME = "暂不合适";

    /**
     * 判定"不合适"时置信度的上限。
     *
     * <p>为什么必须压到这么低：学生（和评委）看的是那个百分比。如果一份幼师简历
     * 被推荐成"Web 前端开发 80%"，这个功能的可信度当场就没了。</p>
     */
    private static final double NOT_MATCHED_MAX_CONFIDENCE = 0.2;

    /**
     * 简历里<b>一个</b>技术特征词都没有时，置信度再高也不可信，压到这个值。
     *
     * <p>这是防"模型硬选一个"的第二道闸：即使模型返回 matched=true、confidence=0.8，
     * 只要简历里没有任何岗位的技术特征词，就说明它其实没有依据。</p>
     */
    private static final double NO_SIGNAL_MAX_CONFIDENCE = 0.35;

    private static final String SYSTEM_PROMPT = """
            你是一位校招岗位顾问，负责根据学生的简历或自我介绍，判断他更适合哪个技术岗位。

            规则：
            1. 只能从给定的岗位列表里选，绝对不要编造岗位 id。
            2. 判断依据是简历里出现的**具体技术栈和项目经历**，不要靠猜测，也不要因为出现"计算机"就随便选。
            3. 如果多个岗位都有证据，选证据更多的那一个。
            4. **如果所有岗位方向的证据都基本没有**（例如简历是教师、销售、仓库管理等非技术背景，
               或者只写了"愿意学习""做事认真"这类空话），**必须返回 `"matched": false`**，
               `recommended` 留空字符串，`confidence` 不超过 0.2，`alternatives` 返回空数组。
               这种情况不要硬选一个岗位 —— 把幼师简历推荐成"Web 前端开发 80%"，只会让人不再相信这个功能。
            5. 理由必须提到简历里的具体内容。**不合适时**，要如实说明这份简历是什么背景
               （例如"简历是幼儿园教师和仓库管理经历"），并给一句可行动的话（例如先补基础、
               或者换一份带技术项目描述的简历）。
            6. `alternatives` 里写的是"**如果他想试这个方向，可以从简历里的哪一点切入**"，
               是正面的、可行动的建议；**不要写"简历里没有提到 XX 技术"这种否定式理由**。
               不合适时这个字段留空。
            """;

    private final LlmService llmService;
    private final PositionService positionService;
    private final ObjectMapper objectMapper;

    /**
     * @param llmService      大模型调用
     * @param positionService 岗位数据（用于构造 prompt 与校验模型返回的 id）
     * @param objectMapper    JSON 解析
     */
    public PositionMatchService(LlmService llmService,
                                PositionService positionService,
                                ObjectMapper objectMapper) {
        this.llmService = llmService;
        this.positionService = positionService;
        this.objectMapper = objectMapper;
    }

    /**
     * 根据简历推荐岗位。
     *
     * @param resumeText 简历或自我介绍文字
     * @return 推荐结果（永不返回 null）
     * @throws ApiException 文本为空或超长时抛 400（请求本身不合法，与模型无关）
     */
    public MatchResult match(String resumeText) {
        String text = resumeText == null ? "" : resumeText.trim();
        if (text.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                    "请先填写简历或自我介绍内容");
        }
        if (text.length() > MAX_RESUME_LENGTH) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                    "简历文字过长（上限 " + MAX_RESUME_LENGTH + " 字），请精简后再提交");
        }

        String raw = null;
        try {
            raw = llmService.chat(SYSTEM_PROMPT, buildUserPrompt(text), MATCH_TEMPERATURE);
        } catch (RuntimeException llmFailure) {
            log.warn("简历匹配调用模型失败，降级为关键词判断：{}", llmFailure.getMessage());
        }

        MatchResult fromModel = parseModelResult(raw, text);
        if (fromModel != null) {
            return fromModel;
        }
        log.info("简历匹配降级为关键词判断（模型结果不可用）");
        return keywordFallback(text);
    }

    /**
     * 把岗位列表和简历拼成 user prompt。
     *
     * @param resumeText 简历文字
     * @return user prompt
     */
    private String buildUserPrompt(String resumeText) {
        StringBuilder sb = new StringBuilder("可选岗位：\n");
        List<PositionService.Position> positions = positionService.listAll().positions();
        for (int i = 0; i < positions.size(); i++) {
            PositionService.Position position = positions.get(i);
            sb.append(i + 1).append(". ").append(position.id())
                    .append("（").append(position.name()).append("）：")
                    .append(String.join("、", position.focus()))
                    .append('\n');
        }
        sb.append("\n学生简历/自我介绍：\n").append(resumeText).append("\n\n");
        sb.append("""
                请只输出一个 JSON 对象，不要输出任何解释性文字：
                {
                  "matched": true,
                  "recommended": "推荐的岗位 id（matched 为 false 时留空字符串）",
                  "reason": "一句话理由，必须提到简历里的具体内容，不超过 60 字",
                  "confidence": 0.8,
                  "alternatives": [
                    {"position_id": "另一个岗位 id", "reason": "他想试这个方向的话，可以从简历里的哪一点切入（正面表述，一句话）"}
                  ]
                }

                注意：`matched` 表示"这份简历到底适合不适合上面列出的技术岗位"。
                判断不出、或明显是其它行业背景时，必须老老实实给 false ——
                宁可说"暂不合适"，也不要为了填空而硬选一个岗位。
                """);
        return sb.toString();
    }

    /**
     * 解析模型输出；任何一层失败都返回 null，由调用方降级。
     *
     * <p>解析策略和追问判断保持一致：剥代码围栏 → 截取第一个 { 到最后一个 } →
     * Jackson 解析 → 校验 recommended 是真实岗位 id。</p>
     *
     * <p><b>matched=false 是合法结果</b>，不是解析失败：简历跟所有技术岗位都没关系时，
     * 这里要如实地返回"暂不合适"，并把置信度压到 0.2 以内。</p>
     *
     * @param raw        模型原始输出
     * @param resumeText 简历原文（用来做"一个技术词都没有"的兜底降置信度）
     * @return 解析结果；不可用时为 null
     */
    private MatchResult parseModelResult(String raw, String resumeText) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cleaned = raw.trim();
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        cleaned = cleaned.substring(start, end + 1);
        try {
            JsonNode root = objectMapper.readTree(cleaned);
            boolean matched = root.path("matched").asBoolean(true);
            String recommendedId = root.path("recommended").asText("").trim();
            String reason = root.path("reason").asText("").trim();

            // 模型说"不合适"，或者没给岗位 id —— 都按"暂不合适"返回，不硬选
            if (!matched || recommendedId.isEmpty()) {
                double confidence = root.path("confidence").asDouble(NOT_MATCHED_MAX_CONFIDENCE);
                confidence = Math.max(0.0, Math.min(NOT_MATCHED_MAX_CONFIDENCE, confidence));
                return new MatchResult(
                        "",
                        NOT_MATCHED_NAME,
                        reason.isEmpty() ? notMatchedReason(resumeText) : reason,
                        confidence,
                        List.of(),
                        false);
            }

            Optional<PositionService.Position> recommended = positionService.findById(recommendedId);
            if (recommended.isEmpty()) {
                // 模型编了个不存在的岗位 —— 宁可降级，也不能把假 id 给前端
                log.warn("模型返回了不存在的岗位 id：{}，降级处理", recommendedId);
                return null;
            }

            double confidence = root.path("confidence").asDouble(DEFAULT_CONFIDENCE);
            confidence = Math.max(0.0, Math.min(1.0, confidence));

            // 第二道闸：简历里一个技术词都没有，就不该给出高置信度，哪怕模型很自信
            if (!hasAnyTechSignal(resumeText) && confidence > NO_SIGNAL_MAX_CONFIDENCE) {
                log.info("简历里没有任何技术特征词，置信度从 {} 压到 {}", confidence, NO_SIGNAL_MAX_CONFIDENCE);
                confidence = NO_SIGNAL_MAX_CONFIDENCE;
            }

            List<Alternative> alternatives = new ArrayList<>();
            JsonNode altNode = root.path("alternatives");
            if (altNode.isArray()) {
                for (JsonNode node : altNode) {
                    String altId = node.path("position_id").asText("").trim();
                    Optional<PositionService.Position> alt = positionService.findById(altId);
                    if (alt.isPresent() && !altId.equals(recommendedId)) {
                        alternatives.add(new Alternative(altId, alt.get().name(),
                                node.path("reason").asText("").trim()));
                    }
                }
            }

            return new MatchResult(
                    recommendedId,
                    recommended.get().name(),
                    reason.isEmpty() ? "根据简历里提到的技术栈判断，这个岗位更匹配。" : reason,
                    confidence,
                    alternatives,
                    true);
        } catch (Exception parseFailure) {
            log.warn("简历匹配结果解析失败：{}", parseFailure.getMessage());
            return null;
        }
    }

    /**
     * 简历里是否出现任意一个岗位的技术特征词。
     *
     * @param text 简历原文
     * @return true 表示至少命中一个技术特征词
     */
    private boolean hasAnyTechSignal(String text) {
        String lower = text == null ? "" : text.toLowerCase(Locale.ROOT);
        return positionService.listAll().positions().stream()
                .anyMatch(position -> countHits(lower, positionService.matchSignalsOf(position.id())) > 0);
    }

    /**
     * 模型没给理由时，"暂不合适"的兜底文案。
     *
     * @param resumeText 简历原文（只在需要提示"没识别到技术词"时用）
     * @return 一句可读的说明
     */
    private String notMatchedReason(String resumeText) {
        if (hasAnyTechSignal(resumeText)) {
            return "这份简历和当前几个技术岗位的技术要求差距较大，暂时给不出匹配建议。";
        }
        return "简历里没有看到与后端、前端、测试或数据相关的技术栈和项目经历，"
                + "可以先补充一段技术项目描述，或换一份技术简历试试。";
    }

    /**
     * 关键词降级：数一数简历里哪个岗位的特征词最多。
     *
     * <p>为什么不再写成"前端 vs 后端"二选一：岗位已扩到 4 个，
     * 二选一逻辑会让测试开发、数据开发永远匹配不到（任何简历都会被塞进 java-backend / web-frontend）。
     * 现在按<b>任意岗位数</b>排序取最高，特征词从
     * {@link PositionService#matchSignalsOf(String)} 取，加岗位不用改这里。</p>
     *
     * <p>全岗 0 命中时沿用「暂不合适」，不硬塞岗位 —— 这条是 12/14 修过的老问题：
     * 一份幼师简历曾被推荐成「Web 前端开发 80%」。</p>
     *
     * @param text 简历文字
     * @return 推荐结果（置信度标 0.5，如实说明这只是粗略判断）
     */
    private MatchResult keywordFallback(String text) {
        String lower = text.toLowerCase(Locale.ROOT);

        // 按命中数从多到少；同分时保持岗位定义顺序，保证同一份简历每次结果一致
        List<PositionService.Position> ranked = positionService.listAll().positions().stream()
                .map(position -> Map.entry(position,
                        countHits(lower, positionService.matchSignalsOf(position.id()))))
                .filter(entry -> entry.getValue() > 0)
                .sorted(Map.Entry.<PositionService.Position, Integer>comparingByValue(Comparator.reverseOrder()))
                .map(Map.Entry::getKey)
                .toList();

        if (ranked.isEmpty()) {
            return new MatchResult("", NOT_MATCHED_NAME, notMatchedReason(text),
                    NOT_MATCHED_MAX_CONFIDENCE, List.of(), false);
        }

        PositionService.Position best = ranked.get(0);
        int bestHits = countHits(lower, positionService.matchSignalsOf(best.id()));
        String reason = "从简历里识别到最多「" + best.name() + "」相关的技术关键词（"
                + bestHits + " 处），暂时推荐这个岗位。";

        List<Alternative> alternatives = new ArrayList<>();
        for (PositionService.Position other : ranked.subList(1, Math.min(ranked.size(), 3))) {
            int otherHits = countHits(lower, positionService.matchSignalsOf(other.id()));
            alternatives.add(new Alternative(other.id(), other.name(),
                    "简历里也有 " + otherHits + " 处与" + other.name() + "相关的内容，可以一试。"));
        }

        return new MatchResult(best.id(), best.name(), reason, FALLBACK_CONFIDENCE, alternatives);
    }

    /**
     * 统计命中词数。
     *
     * @param lowerText  已转小写的文本
     * @param signals    特征词
     * @return 命中次数
     */
    private int countHits(String lowerText, List<String> signals) {
        int hits = 0;
        for (String signal : signals) {
            // 纯英文/数字的词要按"整词"匹配：否则 "mysql" 里的 "sql" 会被算成 1 次命中，
            // 一份纯后端简历就凭空多了数据开发的分数（实测把这个岗位排到了备选第一位）。
            if (isAsciiWord(signal)) {
                hits += countAsciiWordHits(lowerText, signal);
            } else {
                int from = 0;
                while (true) {
                    int index = lowerText.indexOf(signal, from);
                    if (index < 0) {
                        break;
                    }
                    hits++;
                    from = index + signal.length();
                }
            }
        }
        return hits;
    }

    /**
     * 是否是纯 ASCII 的单词型特征词（如 {@code sql}、{@code vue}）。
     *
     * <p>中文词不做整词判断：中文没有空格分词，用 indexOf 的包含判断才是对的。</p>
     *
     * @param signal 特征词
     * @return true 表示需要按整词匹配
     */
    private boolean isAsciiWord(String signal) {
        if (signal.isEmpty()) {
            return false;
        }
        for (int i = 0; i < signal.length(); i++) {
            char c = signal.charAt(i);
            if (c > 127 || !Character.isLetterOrDigit(c)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 统计整词命中次数：前后必须不是字母或数字。
     *
     * @param lowerText 已转小写的文本
     * @param word      小写特征词
     * @return 命中次数
     */
    private int countAsciiWordHits(String lowerText, String word) {
        int hits = 0;
        int from = 0;
        while (true) {
            int index = lowerText.indexOf(word, from);
            if (index < 0) {
                break;
            }
            int before = index - 1;
            int after = index + word.length();
            boolean leftOk = before < 0 || !Character.isLetterOrDigit(lowerText.charAt(before));
            boolean rightOk = after >= lowerText.length() || !Character.isLetterOrDigit(lowerText.charAt(after));
            if (leftOk && rightOk) {
                hits++;
            }
            from = index + word.length();
        }
        return hits;
    }

    /**
     * 匹配结果。
     *
     * @param recommended  推荐岗位 id（题库里真实存在；{@code matched=false} 时为空串）
     * @param positionName 推荐岗位中文名（{@code matched=false} 时是「暂不合适」）
     * @param reason       推荐理由（至少一句话，不会为空）
     * @param confidence   置信度 0~1（{@code matched=false} 时不超过 0.2）
     * @param alternatives 备选岗位（可能为空数组；{@code matched=false} 时一定是空数组）
     * @param matched      这份简历是否真的适合某个技术岗位
     */
    public record MatchResult(
            @JsonProperty("recommended") String recommended,
            @JsonProperty("position_name") String positionName,
            @JsonProperty("reason") String reason,
            @JsonProperty("confidence") double confidence,
            @JsonProperty("alternatives") List<Alternative> alternatives,
            @JsonProperty("matched") boolean matched) {

        /**
         * 兼容构造器：默认当作"匹配成功"。
         *
         * <p>为什么保留：老的调用点和测试都只传 5 个参数，加一个组件会让它们全编译失败；
         * 而"匹配成功"本来就是绝大多数情况，用这个重载读起来也更清楚。</p>
         *
         * @param recommended  推荐岗位 id
         * @param positionName 推荐岗位名
         * @param reason       理由
         * @param confidence   置信度
         * @param alternatives 备选岗位
         */
        public MatchResult(String recommended, String positionName, String reason,
                           double confidence, List<Alternative> alternatives) {
            this(recommended, positionName, reason, confidence, alternatives, true);
        }
    }

    /**
     * 备选岗位。
     *
     * @param positionId   岗位 id
     * @param positionName 岗位中文名
     * @param reason       为什么也可以考虑
     */
    public record Alternative(
            @JsonProperty("position_id") String positionId,
            @JsonProperty("position_name") String positionName,
            @JsonProperty("reason") String reason) {
    }
}
