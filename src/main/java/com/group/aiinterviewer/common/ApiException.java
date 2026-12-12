package com.group.aiinterviewer.common;

import org.springframework.http.HttpStatus;

/**
 * 业务异常基类（带错误码的运行时异常）。
 *
 * <p>解决的问题：业务代码里"出错"只要 throw 一个 ApiException（或它的子类），
 * 由 {@code GlobalExceptionHandler} 统一翻译成 HTTP 状态码 + 统一错误体，
 * 这样控制器里就不用写一堆 try/catch，也不会不小心把堆栈丢给前端。</p>
 *
 * <p>为什么继承 RuntimeException：不需要在方法签名上声明 throws，业务代码更干净；
 * 同时它不会像受检异常那样被中间层意外吞掉。</p>
 */
public class ApiException extends RuntimeException {

    /** HTTP 状态码，例如 404 / 503。 */
    private final HttpStatus status;

    /** 机器可读错误码，例如 SESSION_NOT_FOUND，前端靠它做分支。 */
    private final String code;

    /**
     * 构造一个业务异常。
     *
     * @param status  HTTP 状态码
     * @param code    错误码（必须用契约里约定的那几个之一）
     * @param message 中文提示语
     */
    public ApiException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    /**
     * 构造一个业务异常，并保留底层原因（只用于打日志，不会返回给前端）。
     *
     * @param status  HTTP 状态码
     * @param code    错误码
     * @param message 中文提示语
     * @param cause   底层异常
     */
    public ApiException(HttpStatus status, String code, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.code = code;
    }

    /**
     * @return HTTP 状态码
     */
    public HttpStatus getStatus() {
        return status;
    }

    /**
     * @return 错误码
     */
    public String getCode() {
        return code;
    }
}
