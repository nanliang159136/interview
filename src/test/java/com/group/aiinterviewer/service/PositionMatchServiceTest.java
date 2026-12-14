package com.group.aiinterviewer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
        // 岗位扩到 4 个后，备选是"命中数 > 0 的其它岗位"；这份简历只命中前端词，
        // 所以备选可能为空 —— 断言它不重复推荐岗位即可，不再假设一定有一个备选。
        result.alternatives().forEach(alt ->
                assertNotEquals(result.recommended(), alt.positionId(), "备选不应等于推荐岗位"));
    }

    @Test
    @DisplayName("模型不可用 + 后端关键词多 → 降级推荐 java-backend")
    void fallbackToBackend() {
        PositionMatchService.MatchResult result = service.match(BACKEND_RESUME);

        assertEquals("java-backend", result.recommended());
        assertEquals("Java 后端开发", result.positionName());
        assertEquals(0.5, result.confidence(), 1e-9);
        result.alternatives().forEach(alt ->
                assertNotEquals(result.recommended(), alt.positionId(), "备选不应等于推荐岗位"));
    }

    @Test
    @DisplayName("模型不可用 + 测试岗关键词 → 降级推荐 qa-test（不再只认前后端）")
    void fallbackToQaTest() {
        String resume = "做过接口测试，用 Postman 写断言，用 pytest 做过自动化，"
                + "会设计等价类和边界值用例，熟悉缺陷管理和回归流程，也做过 JMeter 压测。";

        PositionMatchService.MatchResult result = service.match(resume);

        assertEquals("qa-test", result.recommended(), "四个岗位里应该选中测试开发");
        assertEquals("测试开发工程师", result.positionName());
        assertEquals(0.5, result.confidence(), 1e-9);
    }

    @Test
    @DisplayName("模型不可用 + 数据岗关键词 → 降级推荐 data-dev")
    void fallbackToDataDev() {
        String resume = "做过数仓开发，用 Hive 和 Spark 写 ETL 任务，用 Python 和 pandas 做数据清洗，"
                + "负责指标口径定义和数据质量校验。";

        PositionMatchService.MatchResult result = service.match(resume);

        assertEquals("data-dev", result.recommended(), "四个岗位里应该选中数据开发");
        assertEquals("数据开发工程师", result.positionName());
    }

    @Test
    @DisplayName("mysql 里的 sql 不算数据开发命中（整词匹配）")
    void asciiSignalsMatchWholeWordOnly() {
        // 只有 mysql，没有独立的 sql 关键词：不应该给数据开发加分
        PositionMatchService.MatchResult result = service.match(
                "用 MySQL 存数据，写过一些 Java 接口，熟悉 Spring Boot 和 Redis。");

        assertEquals("java-backend", result.recommended());
        result.alternatives().forEach(alt ->
                assertNotEquals("data-dev", alt.positionId(), "mysql 不应被算成 sql 命中"));
    }

    @Test
    @DisplayName("模型不可用 + 一个技术词都没有 → 暂不合适，而不是硬塞一个岗位")
    void fallbackWithoutSignals() {
        PositionMatchService.MatchResult result = service.match("我是计算机专业的学生，平时喜欢写代码，也很愿意学习新东西。");

        assertFalse(result.matched(), "没有任何技术证据时不该硬推荐岗位");
        assertEquals("", result.recommended(), "matched=false 时不能给出岗位 id");
        assertEquals("暂不合适", result.positionName());
        assertTrue(result.confidence() <= 0.2, "暂不合适时置信度必须压到 0.2 以内");
        assertTrue(result.alternatives().isEmpty(), "暂不合适时不该给备选岗位");
        assertFalse(result.reason().isBlank());
    }

    @Test
    @DisplayName("回归：幼师 / 仓库管理这类非技术简历 → 暂不合适（不能推荐成 Web 前端 80%）")
    void doesNotForcePositionOnNonTechnicalResume() {
        String teacherResume = "魏英枝，38 岁，有 7 年幼师工作经验，做过主班老师和仓库管理。"
                + "个人优势：耐心好、会沟通、说话清晰、服务意识强、做事认真仔细、愿意主动学习。"
                + "工作经历：负责幼儿园班级管理和日常教学，善于处理家长咨询与幼儿情绪问题。";

        PositionMatchService.MatchResult result = service.match(teacherResume);

        assertFalse(result.matched(), "非技术背景不该被判成匹配");
        assertEquals("暂不合适", result.positionName());
        assertTrue(result.confidence() <= 0.2,
                "实测踩过的坑：这类简历曾被推荐成 Web 前端开发 80%，现在必须压到 0.2 以内，实际 "
                        + result.confidence());
        assertTrue(result.reason().contains("技术") || result.reason().contains("项目"),
                "理由要说清楚为什么给不出建议，而不是只说'没有 Java 关键词'：" + result.reason());
    }

    @Test
    @DisplayName("模型返回 matched=false 时，即使它给了 0.9 的置信度也要压到 0.2 以内")
    void clampsConfidenceWhenModelSaysNotMatched() {
        LlmService stub = new LlmService("stub-key", "http://127.0.0.1:1", "stub-model") {
            @Override
            public String chat(String system, String user, double temperature) {
                return "{\"matched\":false,\"recommended\":\"\","
                        + "\"reason\":\"简历是幼儿园教师和仓库管理经历，与这两个技术岗位不相关\","
                        + "\"confidence\":0.9,\"alternatives\":[]}";
            }
        };
        PositionMatchService stubService =
                new PositionMatchService(stub, positionService, new ObjectMapper());

        PositionMatchService.MatchResult result = stubService.match("有 7 年幼师工作经验，做过主班老师。");

        assertFalse(result.matched());
        assertEquals("暂不合适", result.positionName());
        assertTrue(result.confidence() <= 0.2, "模型给的 0.9 必须被压到 0.2 以内，实际 " + result.confidence());
        assertTrue(result.alternatives().isEmpty());
    }

    @Test
    @DisplayName("兼容：模型没给 matched 字段的旧格式，仍然按推荐成功处理")
    void toleratesModelOutputWithoutMatchedField() {
        LlmService stub = new LlmService("stub-key", "http://127.0.0.1:1", "stub-model") {
            @Override
            public String chat(String system, String user, double temperature) {
                return "{\"recommended\":\"java-backend\",\"reason\":\"写了 Spring Boot 和 MySQL\","
                        + "\"confidence\":0.8,\"alternatives\":[]}";
            }
        };
        PositionMatchService stubService =
                new PositionMatchService(stub, positionService, new ObjectMapper());

        PositionMatchService.MatchResult result = stubService.match(BACKEND_RESUME);

        assertTrue(result.matched(), "没有 matched 字段时应默认为 true");
        assertEquals("java-backend", result.recommended());
    }

    @Test
    @DisplayName("模型很自信但简历里一个技术词都没有 → 置信度被压到 0.35")
    void clampsConfidenceWhenNoTechSignal() {
        LlmService stub = new LlmService("stub-key", "http://127.0.0.1:1", "stub-model") {
            @Override
            public String chat(String system, String user, double temperature) {
                return "{\"matched\":true,\"recommended\":\"java-backend\","
                        + "\"reason\":\"愿意学习，做事认真\",\"confidence\":0.9,\"alternatives\":[]}";
            }
        };
        PositionMatchService stubService =
                new PositionMatchService(stub, positionService, new ObjectMapper());

        PositionMatchService.MatchResult result = stubService.match("做事认真，愿意主动学习，希望能长期稳定工作。");

        assertTrue(result.matched());
        assertTrue(result.confidence() <= 0.35,
                "简历里没有技术词时不该给出高置信度，实际 " + result.confidence());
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
