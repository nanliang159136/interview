package com.group.aiinterviewer.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * 报告 {@code qa_history[].follow_ups} 的一项：一次追问 + 学生对这次追问的回答。
 *
 * <p>解决的问题：前端"面试回顾"要把追问和追问回答成对显示。早先 {@code follow_ups}
 * 只有追问的问题文本（{@code string[]}），学生对追问的回答被拼进了外层 {@code answer}，
 * 报告页按 {@code {question, answer}} 读对象时两项都是空，看起来像"追问没有回答"。</p>
 *
 * <p>字段命名与前端 {@code report.js} 对齐：{@code question} = 追问的问题，
 * {@code answer} = 学生回答；两者都保证非 null（缺失时为空串）。</p>
 *
 * @param question 追问的问题文本
 * @param answer   学生对这次追问的回答文本（未回答时为空串）
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonPropertyOrder({"question", "answer"})
public record FollowUpItem(String question, String answer) {

    /**
     * 紧凑构造器：两个字段都兜底成空串，保证序列化出来永远是字符串。
     */
    public FollowUpItem {
        question = question == null ? "" : question;
        answer = answer == null ? "" : answer;
    }
}
