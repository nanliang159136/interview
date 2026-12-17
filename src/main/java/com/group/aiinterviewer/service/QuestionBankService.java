package com.group.aiinterviewer.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.group.aiinterviewer.model.Question;
import com.group.aiinterviewer.model.QuestionsFile;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 题库服务：启动时把题库读进内存，之后所有取题都走内存（题库很小，一次读完最省事）。
 *
 * <p>解决的问题：题库文件是 B 同学的产出，随时可能被替换、也可能写错格式。
 * 如果每次取题都去读文件，一旦文件坏了整个面试就卡住；
 * 更糟的是服务直接启动失败，前端连页面都打不开。所以这里的策略是：</p>
 *
 * <ol>
 *   <li>启动时一次性加载，解析时逐字段容错（字段缺失给空列表，字符串数组写错也能接受）；</li>
 *   <li>文件系统找不到 → 用 classpath 里内嵌的 8 道兜底题，保证 B 没交题库时我们也能开发、能演示；</li>
 *   <li>哪怕完全读不到，也只打 error 日志、保持空题库，绝不让服务启动失败。</li>
 * </ol>
 *
 * <p><b>读取优先级</b>（工作目录可能是仓库根目录，也可能是某个子目录，都要能找到）：
 * {@code ./data/questions.json} → {@code ../data/questions.json} → classpath 里的
 * {@code /data/questions.json}（即 src/main/resources/data/questions.json 的兜底 8 题）。</p>
 */
@Service
public class QuestionBankService {

    private static final Logger log = LoggerFactory.getLogger(QuestionBankService.class);

    /** classpath 兜底题库的位置（打在 jar 里的那份）。 */
    private static final String CLASSPATH_QUESTIONS = "/data/questions.json";

    /** 题库文件名。 */
    private static final String QUESTIONS_FILE_NAME = "questions.json";

    /** 解析 JSON 用（不注入 Spring 的 ObjectMapper，保持本类可独立 new 出来做单元测试）。 */
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 全部题目，加载后不再变化。 */
    private final List<Question> questions;

    /** id → 题目，取题时按 id 查，避免每次遍历。 */
    private final Map<String, Question> questionIndex;

    /** 题库来源描述，只用于日志（答辩时能说清"现在用的是哪个文件"）。 */
    private final String sourceDescription;

    /**
     * 构造即加载（Spring 启动时执行一次）。
     *
     * @param dataDir 题库所在目录，来自 app.data-dir，默认 ./data
     */
    public QuestionBankService(@Value("${app.data-dir:./data}") String dataDir) {
        String source = null;
        List<Question> loaded = null;

        for (Path candidate : candidatePaths(dataDir)) {
            if (!Files.isRegularFile(candidate)) {
                continue;
            }
            try {
                QuestionsFile file = parseQuestionsFile(Files.readString(candidate, StandardCharsets.UTF_8));
                loaded = file.questions();
                source = candidate.toAbsolutePath().normalize().toString();
                log.info("题库文件版本 {}（更新于 {}）", file.version(), file.updatedAt());
                break;
            } catch (Exception fileException) {
                // 这个文件坏了就试下一处，不要让一处坏文件拖垮整个服务
                log.warn("读取题库文件失败 {}：{}，继续尝试下一处", candidate, fileException.toString());
            }
        }

        if (loaded == null) {
            loaded = loadFromClasspath();
            if (loaded != null) {
                source = "classpath:" + CLASSPATH_QUESTIONS;
            }
        }

        if (loaded == null) {
            // 理论上不该发生（jar 里一定有兜底题），真发生了也只是"没有题"，服务仍要能起来
            log.error("题库完全为空：文件系统和 classpath 都没有可用的 questions.json，取题将会失败");
            loaded = List.of();
            source = "(无)";
        }

        this.questions = List.copyOf(loaded);
        this.questionIndex = buildIndex(this.questions);
        this.sourceDescription = source;
        log.info("题库加载成功：{} 题（{}），来源：{}",
                this.questions.size(), countByPositionSummary(), source);
    }

    /**
     * 各岗位题数的汇总文案，例如 {@code java-backend 40 题 / qa-test 0 题}。
     *
     * <p>为什么不再写死两个岗位：岗位扩到四个后，日志里只报两个岗位会误导排查。</p>
     *
     * @return 汇总字符串
     */
    private String countByPositionSummary() {
        return this.questions.stream()
                .collect(java.util.stream.Collectors.groupingBy(
                        Question::position, java.util.LinkedHashMap::new,
                        java.util.stream.Collectors.counting()))
                .entrySet().stream()
                .map(entry -> entry.getKey() + " " + entry.getValue() + " 题")
                .collect(java.util.stream.Collectors.joining(" / "));
    }

    /**
     * 取全部题目。
     *
     * @return 不可变列表
     */
    public List<Question> all() {
        return questions;
    }

    /**
     * 按 id 查题。
     *
     * @param qid 题目 id，可为 null
     * @return 题目，找不到时为空
     */
    public Optional<Question> findById(String qid) {
        if (qid == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(questionIndex.get(qid));
    }

    /**
     * 取某个岗位的全部题目。
     *
     * @param positionId 岗位 id
     * @return 该岗位题目列表（无匹配时返回空列表，不返回 null）
     */
    public List<Question> byPosition(String positionId) {
        if (positionId == null) {
            return List.of();
        }
        List<Question> result = new ArrayList<>();
        for (Question question : questions) {
            if (positionId.equals(question.position())) {
                result.add(question);
            }
        }
        return result;
    }

    /**
     * @return 题库来源描述（文件绝对路径或 classpath:...），排查"到底读了哪个文件"时用
     */
    public String getSourceDescription() {
        return sourceDescription;
    }

    /**
     * @return 题目总数
     */
    public int size() {
        return questions.size();
    }

    // ==========================================================
    // 内部实现
    // ==========================================================

    /**
     * 生成候选路径列表：先当前目录下的 data/，再上一级目录下的 data/。
     *
     * @param dataDir 配置的题库目录（默认 ./data）
     * @return 按优先级排序的候选文件路径
     */
    private static List<Path> candidatePaths(String dataDir) {
        String normalized = (dataDir == null || dataDir.isBlank()) ? "./data" : dataDir.trim();
        return List.of(
                Path.of(normalized, QUESTIONS_FILE_NAME),
                Path.of("..", normalized, QUESTIONS_FILE_NAME).normalize()
        );
    }

    /**
     * 从 classpath 读兜底题库。
     *
     * @return 题目列表；读不到返回 null
     */
    private List<Question> loadFromClasspath() {
        try (InputStream inputStream = getClass().getResourceAsStream(CLASSPATH_QUESTIONS)) {
            if (inputStream == null) {
                return null;
            }
            String json = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
            QuestionsFile file = parseQuestionsFile(json);
            log.info("题库文件版本 {}（更新于 {}）", file.version(), file.updatedAt());
            return file.questions();
        } catch (Exception classpathException) {
            log.warn("读取 classpath 兜底题库失败：{}", classpathException.toString());
            return null;
        }
    }

    /**
     * 把 JSON 文本解析成 QuestionsFile —— 逐字段手动解析，专为容错。
     *
     * @param json 文件内容
     * @return 解析结果
     * @throws Exception JSON 语法错误或没有 questions 数组
     */
    QuestionsFile parseQuestionsFile(String json) throws Exception {
        JsonNode root = objectMapper.readTree(json);
        JsonNode arrayNode = root.path("questions");
        if (!arrayNode.isArray()) {
            throw new IllegalArgumentException("题库文件里没有 questions 数组");
        }

        List<Question> parsed = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (JsonNode node : arrayNode) {
            String id = text(node, "id");
            if (id.isBlank()) {
                log.warn("跳过一道没有 id 的题目");
                continue;
            }
            if (!seenIds.add(id)) {
                // id 全局唯一是契约要求；重复了只保留第一条，避免 index 混淆
                log.warn("跳过重复 id 的题目：{}", id);
                continue;
            }
            parsed.add(new Question(
                    id,
                    text(node, "position"),
                    text(node, "category"),
                    node.path("difficulty").asInt(2),
                    text(node, "question"),
                    asStringList(node.get("key_points")),
                    asStringList(node.get("follow_ups")),
                    text(node, "good_answer"),
                    asStringList(node.get("tags"))
            ));
        }
        return new QuestionsFile(root.path("version").asInt(1), text(root, "updated_at"), parsed);
    }

    /**
     * 把任意 JSON 节点读成字符串列表（这是"不让 B 写错就崩"的关键容错点）。
     *
     * <ul>
     *   <li>数组 → 逐项转字符串；</li>
     *   <li>字符串 → 按中文分号「；」或英文分号「;」切开（契约要求数组，但万一写成
     *       "线程安全；CAS" 这种也不能崩）；</li>
     *   <li>其它（缺失 / null / 数字）→ 空列表。</li>
     * </ul>
     *
     * @param node JSON 节点，可为 null
     * @return 永不为 null 的列表
     */
    private static List<String> asStringList(JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode item : node) {
                String value = item.asText("").trim();
                if (!value.isEmpty()) {
                    result.add(value);
                }
            }
            return result;
        }
        if (node.isTextual()) {
            for (String part : node.asText("").split("[；;]")) {
                String value = part.trim();
                if (!value.isEmpty()) {
                    result.add(value);
                }
            }
            return result;
        }
        return List.of();
    }

    /**
     * 读文本字段，缺失时返回空串（不返回 null，后面代码就不用判空）。
     *
     * @param node  JSON 节点
     * @param field 字段名
     * @return 字段值或空串
     */
    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? "" : value.asText("").trim();
    }

    /**
     * 建 id → 题目 的索引。
     *
     * @param list 题目列表
     * @return 不可变索引表
     */
    private static Map<String, Question> buildIndex(List<Question> list) {
        Map<String, Question> index = new LinkedHashMap<>();
        for (Question question : list) {
            index.put(question.id(), question);
        }
        return Map.copyOf(index);
    }

    /**
     * 统计某个岗位的题数，只用于启动日志。
     *
     * @param positionId 岗位 id
     * @return 题数
     */
    private int countByPosition(String positionId) {
        int count = 0;
        for (Question question : questions) {
            if (positionId.equals(question.position())) {
                count++;
            }
        }
        return count;
    }
}
