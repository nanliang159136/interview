package com.group.aiinterviewer.common;

import org.springframework.http.HttpStatus;

/**
 * 大模型调用失败专用异常（契约里的 LLM_UNAVAILABLE / 503）。
 *
 * <p>解决的问题：所有大模型相关的错误（Key 无效、额度用尽、超时、网络不可达）
 * 都收敛成这一个异常类型，控制器一层不用关心细节；
 * 前端只要看到 HTTP 503 + code=LLM_UNAVAILABLE，就知道"是 AI 那边的问题，不是我的请求写错了"，
 * 可以据此提示用户"稍后重试"，而不是白屏。</p>
 */
public class LlmUnavailableError extends ApiException {

    /** 契约固定的错误码。 */
    public static final String CODE = "LLM_UNAVAILABLE";

    /**
     * @param message 中文原因说明（四种情况各一句，见 LlmService 里的常量）
     */
    public LlmUnavailableError(String message) {
        super(HttpStatus.SERVICE_UNAVAILABLE, CODE, message);
    }

    /**
     * @param message 中文原因说明
     * @param cause   底层异常，只写日志
     */
    public LlmUnavailableError(String message, Throwable cause) {
        super(HttpStatus.SERVICE_UNAVAILABLE, CODE, message, cause);
    }
}
