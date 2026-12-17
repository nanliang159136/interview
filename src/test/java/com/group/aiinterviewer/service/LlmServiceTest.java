package com.group.aiinterviewer.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 探活（{@code /api/ping} 背后的 {@link LlmService#isReachable()}）的单元测试。
 *
 * <p>为什么单独测这个：探活是首页那个状态小圆点的唯一数据来源，它一旦抛异常或者
 * 误报，学生看到的就是「AI 服务异常」。实测踩过的坑是<b>一次网络抖动就红 15 秒</b>，
 * 而模型从头到尾都可用 —— 这类误报在答辩现场比真故障更致命，所以要把
 * 「绝不抛异常」「失败结果要缓存、不能每个请求都真打一次」这两条钉住。</p>
 *
 * <p>测试全部指向一个必然连不上的地址（127.0.0.1:1），不发真实网络请求、不花钱。</p>
 */
class LlmServiceTest {

    /** 必然拒绝连接的地址：端口 1 不会有服务监听，用来稳定复现「网络不可用」。 */
    private static final String DEAD_ENDPOINT = "http://127.0.0.1:1";

    @Test
    @DisplayName("没配 Key 时直接判定不可用，不去打网络")
    void unreachableWhenApiKeyBlank() {
        LlmService llmService = new LlmService("", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus");

        assertFalse(llmService.isReachable());
    }

    @Test
    @DisplayName("端点连不上时返回 false，不把异常抛出去")
    void returnsFalseWithoutThrowingWhenEndpointIsDown() {
        LlmService llmService = new LlmService("fake-key-for-test", DEAD_ENDPOINT, "fake-model");

        boolean reachable = llmService.isReachable();

        assertFalse(reachable, "连不上时必须是 false，而且不能让异常冒到接口层");
    }

    @Test
    @DisplayName("失败结果会被缓存：第二次调用不再重试，立刻返回")
    void failureResultIsCached() {
        LlmService llmService = new LlmService("fake-key-for-test", DEAD_ENDPOINT, "fake-model");

        // 第一次：两次尝试 + 300ms 重试间隔，耗时明显
        long firstStart = System.currentTimeMillis();
        assertFalse(llmService.isReachable());
        long firstCost = System.currentTimeMillis() - firstStart;

        // 第二次：落在 5 秒失败缓存里，应该几乎为 0
        long secondStart = System.currentTimeMillis();
        assertFalse(llmService.isReachable());
        long secondCost = System.currentTimeMillis() - secondStart;

        assertTrue(firstCost >= 300, "第一次应该走完「失败 → 等 300ms → 再试一次」，实测 " + firstCost + "ms");
        assertTrue(secondCost < 100, "第二次应命中失败缓存立刻返回，实测 " + secondCost + "ms");
    }
}
