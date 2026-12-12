package com.group.aiinterviewer.model;

/**
 * 统一错误响应体。
 *
 * <p>解决的问题：前端（同学 C）只需要写一套错误处理逻辑，就能解析所有接口的报错。
 * 最终序列化成 JSON 长这样：</p>
 *
 * <pre>
 * { "error": { "code": "SESSION_NOT_FOUND", "message": "面试会话不存在或已过期" } }
 * </pre>
 *
 * <p>为什么用 record：Java 16 起的 record 会自动生成构造器、getter、equals/hashCode，
 * 比手写普通类少几十行样板代码；Jackson 2.17 原生支持 record 序列化，
 * 字段名就是组件名，所以 "error" 这个外层键名不用额外加注解。</p>
 *
 * @param error 错误详情，包含机器可读的 code 和给人看的 message
 */
public record ApiError(ErrorDetail error) {

    /**
     * 错误详情。
     *
     * @param code    错误码，前端用它判断分支，取值见接口契约（如 LLM_UNAVAILABLE）
     * @param message 中文提示语，可以变；code 不可以变
     */
    public record ErrorDetail(String code, String message) {
    }

    /**
     * 便捷工厂方法，避免到处写 new ApiError(new ErrorDetail(...))。
     *
     * @param code    错误码
     * @param message 中文提示语
     * @return 组装好的错误体
     */
    public static ApiError of(String code, String message) {
        return new ApiError(new ErrorDetail(code, message));
    }
}
