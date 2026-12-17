package com.group.aiinterviewer.controller;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.group.aiinterviewer.model.Report;
import com.group.aiinterviewer.model.Session;
import com.group.aiinterviewer.service.PositionService;
import com.group.aiinterviewer.service.SessionStore;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 历史面试记录接口。
 *
 * <p><b>解决什么问题</b>：前端要做一个「历史报告」页，展示"我做过哪几场、分别多少分"。
 * 在此之前后端只有 {@code GET /api/session/{sid}/report}（按 id 取单场），
 * 没有"列出全部"的能力，页面无从渲染。</p>
 *
 * <p><b>为什么不直接返回完整报告</b>：如果列表里每条都带四维分数、亮点、建议、问答历史，
 * 20 条就会是一个几百 KB 的响应，而列表页只需要 9 个字段。
 * 详情的获取路径保持不变：前端点某一条，再调已有的 {@code /report?sid=}。</p>
 */
@RestController
public class HistoryController {

    public static final String TIME_ZONE = "Asia/Shanghai";

    /** 只给列表用的时间格式：前端拿 {@code new Date(str)} 能直接解析。 */
    private static final DateTimeFormatter LIST_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    /** 默认返回条数。 */
    private static final int DEFAULT_LIMIT = 20;

    /** 上限：防止前端传个 10000 把内存里几百个会话全吐出来。 */
    private static final int MAX_LIMIT = 100;

    private final SessionStore sessionStore;
    private final PositionService positionService;

    /**
     * @param sessionStore    会话仓库
     * @param positionService 岗位服务（把 position_id 翻译成中文岗位名给前端直接显示）
     */
    public HistoryController(SessionStore sessionStore, PositionService positionService) {
        this.sessionStore = sessionStore;
        this.positionService = positionService;
    }

    /**
     * 列出已结束的面试记录，最新在前。
     *
     * <p>空列表返回 {@code {"total":0,"sessions":[]}} 而不是 404 —— "没有记录"是正常状态，
     * 前端据此显示空态即可。</p>
     *
     * @param limit 最多返回多少条，默认 20，上限 100
     * @return 历史记录列表
     */
    @GetMapping("/api/sessions")
    public SessionList list(@RequestParam(name = "limit", defaultValue = "" + DEFAULT_LIMIT) int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), MAX_LIMIT);
        List<Session> sessions = sessionStore.listFinished(safeLimit);
        List<SessionBrief> briefs = new ArrayList<>(sessions.size());
        for (Session session : sessions) {
            briefs.add(toBrief(session));
        }
        return new SessionList(briefs.size(), briefs);
    }

    /**
     * 把会话压成列表需要的 9 个字段。
     *
     * @param session 已结束的会话（调用方保证 {@code report != null}）
     * @return 列表项
     */
    private SessionBrief toBrief(Session session) {
        Report report = session.getReport();
        String positionName = positionService.findById(session.getPositionId())
                .map(PositionService.Position::name)
                .orElse(session.getPositionId());
        return new SessionBrief(
                session.getId(),
                session.getPositionId(),
                positionName,
                formatTime(session.getCreatedAt()),
                report == null ? null : report.durationSeconds(),
                report == null ? "empty" : report.status(),
                report == null ? 0 : report.answeredCount(),
                report == null ? 0 : report.totalCount(),
                // overall 可能是 null（empty 报告没有分数），前端要显示 "--" 而不是 NaN
                report == null ? null : report.overall());
    }

    /**
     * 毫秒时间戳 → 本地时间的 ISO 字符串。
     *
     * <p>用带偏移的格式化会让前端 {@code new Date()} 按 UTC 解析成别的时刻，
     * 所以这里输出"本地墙钟时间、无时区后缀"的形式，前端直接显示即可。</p>
     *
     * @param epochMillis 毫秒时间戳
     * @return {@code 2026-12-13T14:03:51}
     */
    private String formatTime(long epochMillis) {
        return Instant.ofEpochMilli(epochMillis)
                .atZone(ZoneId.of(TIME_ZONE))
                .format(LIST_TIME_FORMAT);
    }

    /**
     * 列表响应体。
     *
     * @param total    本次返回的条数（不是历史总数，便于前端直接显示"共 N 条"）
     * @param sessions 记录列表
     */
    public record SessionList(
            @JsonProperty("total") int total,
            @JsonProperty("sessions") List<SessionBrief> sessions) {
    }

    /**
     * 单条历史记录（只含列表需要的字段）。
     *
     * @param sessionId       会话 id，前端点进详情时拼到 {@code report.html?sid=}
     * @param positionId      岗位 id
     * @param positionName    岗位中文名
     * @param createdAt       创建时间 {@code 2026-12-13T14:03:51}
     * @param durationSeconds 面试用时（秒），可能为 null
     * @param status          done / partial / empty
     * @param answeredCount   已作答题目数
     * @param totalCount      计划题目数
     * @param overall         综合分，可能为 null
     */
    public record SessionBrief(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("position_id") String positionId,
            @JsonProperty("position_name") String positionName,
            @JsonProperty("created_at") String createdAt,
            @JsonProperty("duration_seconds") Long durationSeconds,
            @JsonProperty("status") String status,
            @JsonProperty("answered_count") int answeredCount,
            @JsonProperty("total_count") int totalCount,
            @JsonProperty("overall") Double overall) {
    }
}
