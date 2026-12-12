package com.group.aiinterviewer.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.util.List;

/**
 * 报告里的一条问答记录。
 *
 * <p>解决的问题：报告页要还原"每道题学生怎么答的、被追问了什么、是不是放弃了"。
 * 契约里一条记录只有<b>一个 answer</b> 和一个 {@code follow_ups} 数组，
 * 说明它按"题目"聚合，而不是按"每次提交"一条 —— 所以 {@code ScoringService} 会把
 * 同一道题的多轮作答合并成一条（多轮回答用换行拼接，追问问题进 followUps）。</p>
 *
 * @param qid       题目 id
 * @param question  题干（原题，不是追问）
 * @param answer    学生在这道题上的全部回答（多轮用换行连接）
 * @param followUps 这道题上问出去的追问（按顺序）
 * @param abandoned 是否被判定为放弃作答（该题任意一轮放弃即为 true）
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonPropertyOrder({"qid", "question", "answer", "follow_ups", "abandoned"})
public record QaHistoryItem(
        String qid,
        String question,
        String answer,
        @JsonProperty("follow_ups") List<String> followUps,
        boolean abandoned) {

    /**
     * 紧凑构造器：followUps 兜底为空列表（契约要求数组，不能是 null）。
     */
    public QaHistoryItem {
        followUps = followUps == null ? List.of() : List.copyOf(followUps);
    }
}
