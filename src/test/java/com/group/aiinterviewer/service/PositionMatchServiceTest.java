package com.group.aiinterviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.group.aiinterviewer.common.ApiException;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * 简历匹配服务的单元测试。
 *
 * <p><b>为什么重点测「降级」而不是「模型判断得准不准」</b>：
 * 判断准不准取决于模型，不适合写成断言（同一个模型两次结果都可能不同）。
 * 但「模型挂掉时不能报 500」是代码责任 —— 这里用空 Key 的 {@link LlmService} 让调用必然失败，
 * 验证服务能退回关键词判断，把 200 和一份可用的推荐返回给前端。</p>
 */
class PositionMatchServiceTest {

    /** 空 Key 的 LlmService：任何 chat 调用都会抛 LlmUnavailableError，用来模拟"模型不可用"。 */
    private final LlmService deadLlm = new LlmService(
            "", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus");

    private final PositionService positionService = new PositionService();

    private final PositionMatchService service =
            new PositionMatchService(deadLlm, positionService, new ObjectMapper());

    private static final String FRONTEND_RESUME =
            "计算机专业大三，做过两个前端项目。用 Vue3 和 Element Plus 写了后台管理系统，"
            + "负责页面布局和组件封装，还用 JavaScript 做过移动端 H5 活动页，熟悉 CSS 动画。";

    private static final String BACKEND_RESUME =
            "做过校园二手交易平台，用 Spring Boot 写后端接口，MySQL 做数据存储，"
            + "Redis 做缓存，还用 JVM 工具排查过一次 OOM，熟悉 Java 并发和线程池。";

    @Test
    @DisplayName("空简历 → 400 INVALID_INPUT")
    void rejectEmptyResume() {
        ApiException ex = assertThrows(ApiException.class, () -> service.match("   "));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatus());
        assertEquals("INVALID_INPUT", ex.getCode());
        assertTrue(ex.getMessage().contains("简历"));
    }

    @Test
    @DisplayName("简历超 2000 字 → 400 INVALID_INPUT")
    void rejectTooLongResume() {
        String tooLong = "啊".repeat(2001);
        ApiException ex = assertThrows(ApiException.class, () -> service.match(tooLong));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatus());
        assertEquals("INVALID_INPUT", ex.getCode());
    }

    @Test
    @DisplayName("模型不可用 + 前端关键词多 → 降级推荐 web-frontend")
    void fallbackToFrontend() {
        PositionMatchService.MatchResult result = service.match(FRONTEND_RESUME);

        assertEquals("web-frontend", result.recommended());
        assertEquals("Web 前端开发", result.positionName());
        assertFalse(result.reason().isBlank());
        // 降级时置信度固定 0.5，如实反映"这只是关键词猜的"
        assertEquals(0.5, result.confidence(), 1e-9);
        assertEquals(1, result.alternatives().size());
        assertEquals("java-backend", result.alternatives().get(0).positionId());
    }

    @Test
    @DisplayName("模型不可用 + 后端关键词多 → 降级推荐 java-backend")
    void fallbackToBackend() {
        PositionMatchService.MatchResult result = service.match(BACKEND_RESUME);

        assertEquals("java-backend", result.recommended());
        assertEquals("Java 后端开发", result.positionName());
        assertEquals(0.5, result.confidence(), 1e-9);
        assertEquals("web-frontend", result.alternatives().get(0).positionId());
    }

    @Test
    @DisplayName("模型不可用 + 无明显关键词 → 兜底 java-backend，且不抛异常")
    void fallbackWithoutSignals() {
        PositionMatchService.MatchResult result = service.match("我是计算机专业的学生，平时喜欢写代码，也很愿意学习新东西。");

        assertEquals("java-backend", result.recommended());
        assertFalse(result.reason().isBlank());
    }

    @Test
    @DisplayName("每份结果都只返回题库里真实存在的岗位")
    void alwaysReturnsRealPositionIds() {
        List<String> validIds = positionService.listAll().positions().stream()
                .map(PositionService.Position::id)
                .toList();

        for (String resume : List.of(FRONTEND_RESUME, BACKEND_RESUME)) {
            PositionMatchService.MatchResult result = service.match(resume);
            assertTrue(validIds.contains(result.recommended()),
                    "推荐了不存在的岗位：" + result.recommended());
            result.alternatives().forEach(alt ->
                    assertTrue(validIds.contains(alt.positionId()),
                            "备选里出现不存在的岗位：" + alt.positionId()));
        }
    }

    @Test
    @DisplayName("备选岗位不会和推荐岗位重复")
    void alternativesNeverRepeatRecommended() {
        PositionMatchService.MatchResult result = service.match(BACKEND_RESUME);
        result.alternatives().forEach(alt ->
                assertFalse(alt.positionId().equals(result.recommended()),
                        "备选岗位和推荐岗位重复了"));
    }
}
