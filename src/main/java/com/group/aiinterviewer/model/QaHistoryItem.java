package com.group.aiinterviewer.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.util.List;

/**
 * 报告里的一条问答记录。
 *
 * <p>解决的问题：报告页要还原"每道题学生怎么答的、被追问了什么、是不是放弃了"。
 * 契约里一条记录按"题目"聚合（一道题追问 2 次会有 3 次提交，但只出一条），
 * 所以 {@code ScoringService} 会把同一道题的多轮作答合并成一条。</p>
 *
 * @param qid       题目 id
 * @param question  题干（原题，不是追问）
 * @param answer    学生对<b>原题</b>的回答（首轮）；追问的回答不拼进来，放在 follow_ups 里
 * @param followUps 这道题上的追问与对应回答（按顺序；每项 {question, answer}）
 * @param abandoned 是否被判定为放弃作答（该题任意一轮放弃即为 true）
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonPropertyOrder({"qid", "question", "answer", "follow_ups", "abandoned"})
public record QaHistoryItem(
        String qid,
        String question,
        String answer,
        @JsonProperty("follow_ups") List<FollowUpItem> followUps,
        boolean abandoned) {

    /**
     * 紧凑构造器：followUps 兜底为空列表（契约要求数组，不能是 null）。
     */
    public QaHistoryItem {
        followUps = followUps == null ? List.of() : List.copyOf(followUps);
    }

    /**
     * 这道题全部的学生回答（原题回答 + 各追问回答，按顺序用换行拼接）。
     *
     * <p>只给打分/检索等内部逻辑用，不参与 JSON 输出：规则兜底的命中率、字数、
     * 证据校验都要看完整对话，不能只看首轮；外层 {@code answer} 字段只放首轮。</p>
     *
     * @return 完整回答文本（可能为空串，永不为 null）
     */
    public String fullAnswerText() {
        StringBuilder merged = new StringBuilder();
        String first = answer == null ? "" : answer.trim();
        if (!first.isEmpty()) {
            merged.append(first);
        }
        for (FollowUpItem followUp : followUps) {
            String text = followUp.answer() == null ? "" : followUp.answer().trim();
            if (text.isEmpty()) {
                continue;
            }
            if (merged.length() > 0) {
                merged.append('\n');
            }
            merged.append(text);
        }
        return merged.toString();
    }
}
