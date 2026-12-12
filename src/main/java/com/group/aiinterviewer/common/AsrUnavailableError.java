package com.group.aiinterviewer.common;

import org.springframework.http.HttpStatus;

/**
 * 语音识别不可用专用异常（契约里的 ASR_UNAVAILABLE）。
 *
 * <p>解决的问题：ASR 这边的失败原因很多（没配 Key、转码工具缺失、厂商超时、厂商报错），
 * 但它们对<b>前端</b>来说只有一句话有用："这条路走不通，请改用文字作答"。
 * 所以全部收敛成同一个 {@code code=ASR_UNAVAILABLE}，前端只判这一个码就能弹出提示，
 * 不用为每种原因写一个分支。</p>
 *
 * <p><b>为什么状态码有两个</b>：契约同时要求"未配置/转码不可用 → 503"和
 * "识别超过 20 秒 → 504"。也就是说 <b>同一个错误码可以对应不同状态码</b> ——
 * 状态码表达"是哪一类故障"（服务不可用 vs 网关超时），code 表达"业务上是哪条链路不通"。
 * 所以这个类保留了可传 {@link HttpStatus} 的构造器，不要"统一"成一种状态码。</p>
 */
public class AsrUnavailableError extends ApiException {

    /** 契约固定的错误码。 */
    public static final String CODE = "ASR_UNAVAILABLE";

    /**
     * 默认按 503 抛出（未配置服务、转码工具缺失、厂商报错都用它）。
     *
     * @param message 中文原因说明（对用户可读，能指导他"改用文字作答"）
     */
    public AsrUnavailableError(String message) {
        super(HttpStatus.SERVICE_UNAVAILABLE, CODE, message);
    }

    /**
     * 需要指定状态码时用它（例如识别超时必须是 504）。
     *
     * @param status  状态码，只允许 503 / 504 两种语义
     * @param message 中文原因说明
     */
    public AsrUnavailableError(HttpStatus status, String message) {
        super(status, CODE, message);
    }

    /**
     * @param message 中文原因说明
     * @param cause   底层异常（只写日志，绝不返回前端）
     */
    public AsrUnavailableError(String message, Throwable cause) {
        super(HttpStatus.SERVICE_UNAVAILABLE, CODE, message, cause);
    }
}
