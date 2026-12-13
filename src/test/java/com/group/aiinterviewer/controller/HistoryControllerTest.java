package com.group.aiinterviewer.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.group.aiinterviewer.model.QaHistoryItem;
import com.group.aiinterviewer.model.Report;
import com.group.aiinterviewer.model.ReportScores;
import com.group.aiinterviewer.model.Session;
import com.group.aiinterviewer.service.PositionService;
import com.group.aiinterviewer.service.SessionStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 历史面试记录接口的单元测试。
 *
 * <p><b>重点验证「过滤规则」</b>：列表只应包含「已结束且有报告」的会话。
 * 中途关掉页面、一题没答的会话不该出现在历史里 —— 它们没分数可展示，
 * 混进来只会让列表出现一堆 "--" 的空条目。</p>
 */
class HistoryControllerTest {

    private Path tempDir;
    private SessionStore sessionStore;
    private HistoryController controller;

    @BeforeEach
    void setUp() throws IOException {
        tempDir = Files.createTempDirectory("history-test-");
        sessionStore = new SessionStore(tempDir.toString());
        controller = new HistoryController(sessionStore, new PositionService());
    }

    @AfterEach
    void tearDown() throws IOException {
        if (tempDir != null && Files.exists(tempDir)) {
            try (var walk = Files.walk(tempDir)) {
                walk.sorted((a, b) -> b.compareTo(a)).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // 清理失败不影响测试结论
                    }
                });
            }
        }
    }

    @Test
    @DisplayName("没有会话 → total=0 且 sessions 为空数组（不是 404）")
    void emptyWhenNoSession() {
        HistoryController.SessionList result = controller.list(20);

        assertEquals(0, result.total());
        assertTrue(result.sessions().isEmpty());
    }

    @Test
    @DisplayName("只列已结束且有报告的会话，未结束的不出现")
    void onlyFinishedWithReport() {
        Session finished = finishedSession("java-backend");
        Session unfinished = sessionStore.create("java-backend");
        sessionStore.save(unfinished);

        HistoryController.SessionList result = controller.list(20);

        assertEquals(1, result.total());
        assertEquals(finished.getId(), result.sessions().get(0).sessionId());
        assertTrue(result.sessions().stream()
                .noneMatch(s -> s.sessionId().equals(unfinished.getId())),
                "未结束的会话不应该出现在历史里");
    }

    @Test
    @DisplayName("已结束但没有报告的会话也不出现")
    void skipFinishedWithoutReport() {
        Session stuck = sessionStore.create("web-frontend");
        stuck.setFinished(true);
        sessionStore.save(stuck);

        HistoryController.SessionList result = controller.list(20);

        assertEquals(0, result.total());
    }

    @Test
    @DisplayName("按创建时间倒序，最新的在前")
    void newestFirst() {
        Session older = finishedSession("java-backend");
        older.setCreatedAt(1_000_000L);
        sessionStore.save(older);

        Session newer = finishedSession("web-frontend");
        newer.setCreatedAt(2_000_000L);
        sessionStore.save(newer);

        HistoryController.SessionList result = controller.list(20);

        assertEquals(2, result.total());
        assertEquals(newer.getId(), result.sessions().get(0).sessionId());
        assertEquals(older.getId(), result.sessions().get(1).sessionId());
    }

    @Test
    @DisplayName("limit 生效，且非法值被夹到合法区间")
    void limitWorks() {
        for (int i = 0; i < 5; i++) {
            finishedSession("java-backend");
        }

        assertEquals(2, controller.list(2).total());
        // limit=0 应被夹到 1，而不是返回空列表
        assertEquals(1, controller.list(0).total());
        // limit 超过上限也只会返回上限内的数量，不会抛异常
        assertEquals(5, controller.list(9999).total());
    }

    @Test
    @DisplayName("岗位 id 翻译成中文岗位名，时间格式化成 ISO 无时区形式")
    void positionNameAndTimeFormatted() {
        Session session = finishedSession("web-frontend");

        HistoryController.SessionBrief brief = controller.list(20).sessions().get(0);

        assertEquals(session.getId(), brief.sessionId());
        assertEquals("web-frontend", brief.positionId());
        assertEquals("Web 前端开发", brief.positionName());
        assertTrue(brief.createdAt().matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}"),
                "created_at 应该是 2026-12-13T14:03:51 这种格式，实际：" + brief.createdAt());
    }

    @Test
    @DisplayName("空报告的 overall 为 null（前端显示 --，而不是 NaN）")
    void overallNullForEmptyReport() {
        Session empty = sessionStore.create("java-backend");
        empty.setFinished(true);
        empty.setReport(emptyReport(empty.getId()));
        sessionStore.save(empty);

        HistoryController.SessionBrief brief = controller.list(20).sessions().get(0);

        assertEquals("empty", brief.status());
        assertNull(brief.overall(), "一题没答的报告不该有分数");
        assertEquals(0, brief.answeredCount());
    }

    // ==========================================================
    // 测试夹具
    // ==========================================================

    /**
     * 造一场「已结束且有正常报告」的会话。
     *
     * @param positionId 岗位 id
     * @return 已落盘的会话
     */
    private Session finishedSession(String positionId) {
        Session session = sessionStore.create(positionId);
        session.setFinished(true);
        session.setReport(doneReport(session.getId()));
        sessionStore.save(session);
        return session;
    }

    private Report doneReport(String sessionId) {
        return new Report(
                sessionId, "java-backend", "Java 后端开发",
                120L, 8, 8,
                new ReportScores(3.5, 3.0, 4.0, 3.5),
                3.5,
                List.of("亮点一条"), List.of("不足一条"), List.of("建议一条"),
                List.of(), List.<QaHistoryItem>of(),
                Report.STATUS_DONE);
    }

    private Report emptyReport(String sessionId) {
        return new Report(
                sessionId, "java-backend", "Java 后端开发",
                30L, 0, 8,
                new ReportScores(null, null, null, null),
                null,
                List.of("本次未作答"), List.of(), List.of(),
                List.of(), List.<QaHistoryItem>of(),
                Report.STATUS_EMPTY);
    }
}
