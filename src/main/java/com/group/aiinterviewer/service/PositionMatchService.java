package com.group.aiinterviewer.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.group.aiinterviewer.common.ApiException;
import java.util.ArrayList;
import java.util.List;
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

    /** 前端/后端各自的特征词，命中越多越倾向该岗位。 */
    private static final List<String> FRONTEND_SIGNALS = List.of(
            "前端", "vue", "react", "html", "css", "javascript", "js", "页面", "组件", "样式", "浏览器", "小程序");
    private static final List<String> BACKEND_SIGNALS = List.of(
            "后端", "java", "spring", "mysql", "数据库", "接口", "jvm", "并发", "redis", "服务端", "sql");

    private static final String SYSTEM_PROMPT = """
            你是一位校招岗位顾问，负责根据学生的简历或自我介绍，判断他更适合哪个技术岗位。

            规则：
            1. 只能从给定的岗位列表里选，绝对不要编造岗位 id。
            2. 判断依据是简历里出现的**具体技术栈和项目经历**，不要靠猜测，也不要因为出现"计算机"就随便选。
            3. 如果简历两边都有，选证据更多的那一边；实在判断不出，选出现次数多的。
            4. 理由必须提到简历里的具体内容，不要写"符合岗位要求"这种空话。
            5. `alternatives` 里写的是"**如果他想试这个方向，可以从简历里的哪一点切入**"，
               是正面的、可行动的建议；**不要写"简历里没有提到 XX 技术"这种否定式理由**。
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

        MatchResult fromModel = parseModelResult(raw);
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
                  "recommended": "推荐的岗位 id",
                  "reason": "一句话理由，必须提到简历里的具体内容，不超过 60 字",
                  "confidence": 0.8,
                  "alternatives": [
                    {"position_id": "另一个岗位 id", "reason": "他想试这个方向的话，可以从简历里的哪一点切入（正面表述，一句话）"}
                  ]
                }
                """);
        return sb.toString();
    }

    /**
     * 解析模型输出；任何一层失败都返回 null，由调用方降级。
     *
     * <p>解析策略和追问判断保持一致：剥代码围栏 → 截取第一个 { 到最后一个 } →
     * Jackson 解析 → 校验 recommended 是真实岗位 id。</p>
     *
     * @param raw 模型原始输出
     * @return 解析结果；不可用时为 null
     */
    private MatchResult parseModelResult(String raw) {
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
            String recommendedId = root.path("recommended").asText("").trim();
            Optional<PositionService.Position> recommended = positionService.findById(recommendedId);
            if (recommended.isEmpty()) {
                // 模型编了个不存在的岗位 —— 宁可降级，也不能把假 id 给前端
                log.warn("模型返回了不存在的岗位 id：{}，降级处理", recommendedId);
                return null;
            }

            double confidence = root.path("confidence").asDouble(DEFAULT_CONFIDENCE);
            confidence = Math.max(0.0, Math.min(1.0, confidence));
            String reason = root.path("reason").asText("").trim();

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
                    alternatives);
        } catch (Exception parseFailure) {
            log.warn("简历匹配结果解析失败：{}", parseFailure.getMessage());
            return null;
        }
    }

    /**
     * 关键词降级：数一数简历里哪边的特征词更多。
     *
     * @param text 简历文字
     * @return 推荐结果（置信度标 0.5，如实说明这只是粗略判断）
     */
    private MatchResult keywordFallback(String text) {
        String lower = text.toLowerCase();
        int frontendHits = countHits(lower, FRONTEND_SIGNALS);
        int backendHits = countHits(lower, BACKEND_SIGNALS);

        boolean pickFrontend = frontendHits > backendHits;
        String recommendedId = pickFrontend ? "web-frontend" : "java-backend";
        String otherId = pickFrontend ? "java-backend" : "web-frontend";

        String reason = "从简历里识别到更多「"
                + (pickFrontend ? "前端" : "后端")
                + "」相关的技术关键词（" + (pickFrontend ? frontendHits : backendHits)
                + " 处），暂时推荐这个岗位。";

        List<Alternative> alternatives = new ArrayList<>();
        positionService.findById(otherId).ifPresent(other -> alternatives.add(
                new Alternative(otherId, other.name(),
                        "简历里也出现了「" + (pickFrontend ? "后端" : "前端") + "」相关内容，可以一试。")));

        String name = positionService.findById(recommendedId)
                .map(PositionService.Position::name)
                .orElse(recommendedId);
        return new MatchResult(recommendedId, name, reason, FALLBACK_CONFIDENCE, alternatives);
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
        return hits;
    }

    /**
     * 匹配结果。
     *
     * @param recommended   推荐岗位 id（一定是题库里真实存在的）
     * @param positionName  推荐岗位中文名
     * @param reason        推荐理由（至少一句话，不会为空）
     * @param confidence    置信度 0~1
     * @param alternatives  备选岗位（可能为空数组）
     */
    public record MatchResult(
            @JsonProperty("recommended") String recommended,
            @JsonProperty("position_name") String positionName,
            @JsonProperty("reason") String reason,
            @JsonProperty("confidence") double confidence,
            @JsonProperty("alternatives") List<Alternative> alternatives) {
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
