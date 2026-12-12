package com.group.aiinterviewer.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.util.List;

/**
 * 评分报告（契约 2.2 节 ⑦ 的完整结构）。
 *
 * <p>解决的问题：前端报告页要展示的东西全在这一个对象里。字段名和顺序必须和契约一字不差，
 * 所以用 record + {@code @JsonPropertyOrder} 把顺序显式钉死 —— 这样"拿报告 JSON 对契约"
 * 可以逐行比对，而不是满屏找字段。</p>
 *
 * <p><b>三条铁律在这一层就守住</b>（构造器里做兜底）：</p>
 * <ul>
 *   <li>数组字段永远是数组，没有内容就是 {@code []}，<b>绝不返回 null</b> ——
 *       前端 {@code report.highlights.map(...)} 才不会崩；</li>
 *   <li>{@code answeredCount} 与 {@code qaHistory.size()} 必须自洽（由 ScoringService 保证，构造器不管）；</li>
 *   <li>{@code status} 只能是 done / partial / empty（由 ScoringService 保证）。</li>
 * </ul>
 *
 * <p>为什么 scores / overall 用可空类型：契约规定"一题未答"时 {@code scores} 四个值为 null、
 * {@code overall} 为 null。用 double 基本类型就表达不了"没有分"这件事，会变成 0.0，前端会显示 0 分。</p>
 *
 * @param sessionId       会话 id
 * @param positionId      岗位 id
 * @param positionName    岗位中文名（前端标题用，不用自己查岗位表）
 * @param durationSeconds 面试时长（秒）= 生成报告时间 - 会话创建时间
 * @param answeredCount   已作答题数 = qaHistory.size()（服务端算，不信模型）
 * @param totalCount      总题数（默认 8）
 * @param scores          四维评分，empty 场景为 null 字段
 * @param overall         总分 = 四项平均（服务端算，不信模型），empty 场景为 null
 * @param highlights      亮点（必须能引用学生原话）
 * @param weaknesses      不足
 * @param suggestions     建议（必须具体可执行）
 * @param references      知识库引用（T-A-06 接入 RAG 前恒为 []）
 * @param qaHistory       问答记录（按题目聚合，一问一条）
 * @param status          done / partial / empty
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonPropertyOrder({
        "session_id", "position_id", "position_name", "duration_seconds",
        "answered_count", "total_count", "scores", "overall",
        "highlights", "weaknesses", "suggestions", "references", "qa_history", "status"})
public record Report(
        @JsonProperty("session_id") String sessionId,
        @JsonProperty("position_id") String positionId,
        @JsonProperty("position_name") String positionName,
        @JsonProperty("duration_seconds") long durationSeconds,
        @JsonProperty("answered_count") int answeredCount,
        @JsonProperty("total_count") int totalCount,
        ReportScores scores,
        Double overall,
        List<String> highlights,
        List<String> weaknesses,
        List<String> suggestions,
        List<Reference> references,
        @JsonProperty("qa_history") List<QaHistoryItem> qaHistory,
        String status) {

    /** 状态：正常完成。 */
    public static final String STATUS_DONE = "done";

    /** 状态：有题目被放弃作答。 */
    public static final String STATUS_PARTIAL = "partial";

    /** 状态：一题未答。 */
    public static final String STATUS_EMPTY = "empty";

    /**
     * 紧凑构造器：把四个集合字段统一兜底成不可变空列表。
     *
     * <p>为什么放在这里而不是让每个调用方自己判空：契约里"数组字段绝不返回 null"是硬要求，
     * 把它写在唯一的出口对象上，就再也不可能漏掉（哪怕以后有人新增一处报告构造）。</p>
     */
    public Report {
        highlights = highlights == null ? List.of() : List.copyOf(highlights);
        weaknesses = weaknesses == null ? List.of() : List.copyOf(weaknesses);
        suggestions = suggestions == null ? List.of() : List.copyOf(suggestions);
        references = references == null ? List.of() : List.copyOf(references);
        qaHistory = qaHistory == null ? List.of() : List.copyOf(qaHistory);
    }
}
