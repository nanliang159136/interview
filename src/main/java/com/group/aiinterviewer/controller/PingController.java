package com.group.aiinterviewer.controller;

import com.group.aiinterviewer.service.LlmService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 健康检查接口。
 *
 * <p>解决的问题：前端需要在页面顶部显示"AI 服务是否可用"的小圆点。
 * 如果在页面加载时真发一次对话去探测，既慢（几秒）又费钱（每次都算 token），
 * 所以这里做的是<b>轻量探测</b>：只看"有没有配 Key"+"能不能用 1 秒超时连上大模型的 /models 接口"。</p>
 *
 * <p>重要：本接口在任何情况下都必须返回 HTTP 200。
 * 没配 Key 时 llm_ok 是 false，但接口本身不能报 500 —— 否则前端连"服务活着"都判断不出来。</p>
 */
@RestController
public class PingController {

    /** 后端版本号，前端可以显示在页脚，出问题时方便确认"你连的是哪一版"。 */
    private static final String VERSION = "0.1.0";

    private final LlmService llmService;

    /**
     * 构造器注入（Spring 唯一推荐的方式）：依赖不可变、便于单元测试。
     *
     * @param llmService 大模型服务，用于做 1 秒轻量探测
     */
    public PingController(LlmService llmService) {
        this.llmService = llmService;
    }

    /**
     * 健康检查。
     *
     * @return JSON：{"msg":"pong","llm_ok":true/false,"version":"0.1.0"}
     */
    @GetMapping("/api/ping")
    public PingResponse ping() {
        return new PingResponse("pong", llmService.isReachable(), VERSION);
    }

    /**
     * 响应体。
     *
     * <p>字段名故意用下划线（llm_ok），是为了和接口契约逐字对齐；
     * record 的组件名会直接变成 JSON 键名，所以命名必须和契约一模一样，
     * 不要"顺手改成 Java 风格的 llmOk"。</p>
     *
     * @param msg     固定 pong
     * @param llm_ok  大模型是否可用
     * @param version 后端版本号
     */
    public record PingResponse(String msg, boolean llm_ok, String version) {
    }
}
