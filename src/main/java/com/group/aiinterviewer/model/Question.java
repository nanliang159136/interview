package com.group.aiinterviewer.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * 题库里的一道题（对应 data/questions.json 的 questions 数组里的一项）。
 *
 * <p>解决的问题：把题库 JSON 的字段变成一个 Java 对象，业务代码就不用到处
 * {@code jsonNode.get("key_points")}，也不用担心字段名拼错。</p>
 *
 * <p>为什么用 record：题目一旦出完就不应该再被改动（不可变），record 天然做到这一点，
 * 而且少写几十行 getter。注意 record 的组件顺序 = JSON 字段顺序，
 * 这里按契约里的顺序排：id → position → category → difficulty → question →
 * key_points → follow_ups → good_answer → tags。</p>
 *
 * <p>为什么不直接 {@code objectMapper.readValue(..., Question.class)}：
 * 因为任务要求「key_points 万一是字符串（写成"线程安全；CAS"）也不能崩」，
 * 而强类型绑定遇到字符串会直接抛异常。所以由 {@code QuestionBankService} 手动逐字段容错解析，
 * 这里的 @JsonProperty 主要用于写清楚"Java 名 ↔ JSON 名"的对应关系，也方便将来直接绑定。</p>
 *
 * @param id         题目唯一编号，例如 JB-T-001，全局唯一、永不复用
 * @param position   所属岗位：java-backend / web-frontend / qa-test / data-dev
 * @param category   题目类型：技术知识 / 项目经历深挖 / 场景题 / 行为题
 * @param difficulty 难度 1~3
 * @param question   题干
 * @param keyPoints  答题要点（判分依据），永远是数组，不会是 null
 * @param followUps  题库预置的追问建议，永远是数组
 * @param goodAnswer 优秀回答范例，用于评分时给模型做参照
 * @param tags       标签，用关键词和岗位 focus 做匹配，永远是数组
 */
public record Question(
        String id,
        String position,
        String category,
        int difficulty,
        String question,
        @JsonProperty("key_points") List<String> keyPoints,
        @JsonProperty("follow_ups") List<String> followUps,
        @JsonProperty("good_answer") String goodAnswer,
        List<String> tags) {

    /**
     * 紧凑构造器：把可能为 null 的集合字段兜底成空列表。
     *
     * <p>为什么需要：后面所有代码都会无脑 {@code question.keyPoints().size()}，
     * 如果这里是 null 就会到处 NPE。在入口处统一保证"集合永远不为 null"，
     * 后面就再也不用写判空，这是最省心的做法。</p>
     */
    public Question {
        keyPoints = keyPoints == null ? List.of() : List.copyOf(keyPoints);
        followUps = followUps == null ? List.of() : List.copyOf(followUps);
        tags = tags == null ? List.of() : List.copyOf(tags);
    }
}
