package com.group.aiinterviewer.model;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * 四维评分。
 *
 * <p>解决的问题：契约规定 {@code scores} 的四个键<b>固定</b>为
 * correctness（正确性）/ depth（深度）/ logic（逻辑）/ match（匹配度），
 * 取值 1.0~5.0 保留一位小数。用 record 把它固定成四个字段，
 * 模型就算返回了第五个键也会在转换时被丢掉，前端不会拿到"多出来的分"。</p>
 *
 * <p>为什么用 {@code Double} 而不是 {@code double}：契约要求"一题未答"时四个值为 <b>null</b>。
 * 基本类型表达不了"没有分"，会变成 0.0 被前端渲染成"0 分"，那是错的。</p>
 *
 * @param correctness 内容正确性
 * @param depth       知识深度
 * @param logic       逻辑严谨性
 * @param match      岗位匹配度
 */
@JsonPropertyOrder({"correctness", "depth", "logic", "match"})
public record ReportScores(
        Double correctness,
        Double depth,
        Double logic,
        Double match) {

    /**
     * 四项是否都是 null（即"没有评分"的 empty 场景）。
     *
     * @return true 表示四项全为 null
     */
    public boolean isAllNull() {
        return correctness == null && depth == null && logic == null && match == null;
    }
}
