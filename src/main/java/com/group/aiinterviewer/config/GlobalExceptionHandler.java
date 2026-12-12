package com.group.aiinterviewer.config;

import com.group.aiinterviewer.common.ApiException;
import com.group.aiinterviewer.model.ApiError;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局异常处理器（整个后端"出错"的唯一出口）。
 *
 * <p>解决的问题：如果没有它，任何一处未捕获的异常都会让 Spring 返回它自带的错误页/错误 JSON，
 * 里面可能带堆栈、带类名。前端拿到的错误结构就不统一了，
 * 更要命的是堆栈属于"内部实现细节"，暴露出去既不专业也不安全。</p>
 *
 * <p>这里把异常分成四类，分别翻译成契约约定的错误体：</p>
 * <ul>
 *   <li>业务异常 ApiException → 用它自带的 状态码 + code + message</li>
 *   <li>参数校验/类型错误 → 400 INVALID_INPUT</li>
 *   <li>访问不存在的接口 → 404（沿用 INVALID_INPUT 码，契约里没有专门的 NOT_FOUND 码）</li>
 *   <li>其它一切异常 → 500 INTERNAL，固定文案，<b>堆栈只写日志，响应里一个字都不给</b></li>
 * </ul>
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 契约里"入参问题"的固定错误码。 */
    private static final String CODE_INVALID_INPUT = "INVALID_INPUT";

    /** 契约里"其它异常"的固定错误码。 */
    private static final String CODE_INTERNAL = "INTERNAL";

    /**
     * 业务异常：状态码、错误码、提示语都由抛出方决定。
     *
     * @param exception 业务异常
     * @param request   当前请求，只用来打日志
     * @return 统一错误体
     */
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiError> handleApiException(ApiException exception, HttpServletRequest request) {
        log.warn("业务异常 {} {} -> {} {}",
                request.getMethod(), request.getRequestURI(), exception.getCode(), exception.getMessage());
        return buildError(exception.getStatus(), exception.getCode(), exception.getMessage());
    }

    /**
     * 参数校验失败（例如后续任务卡里 @NotBlank 的字段传了空串）。
     * 只回传第一条错误，避免前端拼接一长串提示。
     *
     * @param exception 校验异常
     * @param request   当前请求
     * @return 400 INVALID_INPUT
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException exception,
                                                    HttpServletRequest request) {
        FieldError fieldError = exception.getBindingResult().getFieldError();
        String detail = fieldError == null
                ? "请求参数不合法"
                : fieldError.getField() + " " + fieldError.getDefaultMessage();
        log.warn("参数校验失败 {} {} -> {}", request.getMethod(), request.getRequestURI(), detail);
        return buildError(HttpStatus.BAD_REQUEST, CODE_INVALID_INPUT, "请求参数不合法：" + detail);
    }

    /**
     * 请求体不是合法 JSON、路径变量类型不对、缺少必填查询参数 —— 统一算"入参问题"。
     *
     * @param exception 上述几种异常的任意一种
     * @param request   当前请求
     * @return 400 INVALID_INPUT
     */
    @ExceptionHandler({
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class
    })
    public ResponseEntity<ApiError> handleBadRequest(Exception exception, HttpServletRequest request) {
        log.warn("请求格式错误 {} {} -> {}", request.getMethod(), request.getRequestURI(), exception.getMessage());
        return buildError(HttpStatus.BAD_REQUEST, CODE_INVALID_INPUT,
                "请求参数格式不正确，请检查 JSON 字段名与字段类型是否正确");
    }

    /**
     * 访问了不存在的接口（例如手抖输错 /api/positionss）。
     *
     * <p>契约的错误码清单里没有"接口不存在"这一项，这里复用 INVALID_INPUT 并保持 404 状态码，
     * 目的是"至少返回统一错误体"，而不是让前端收到 Spring 默认的错误 JSON。
     * 这一点已在任务报告中标注为契约外的补充。</p>
     *
     * @param exception 无匹配处理器 / 找不到静态资源
     * @param request   当前请求
     * @return 404 + 统一错误体
     */
    @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
    public ResponseEntity<ApiError> handleNotFound(Exception exception, HttpServletRequest request) {
        log.warn("接口不存在 {} {}", request.getMethod(), request.getRequestURI());
        return buildError(HttpStatus.NOT_FOUND, CODE_INVALID_INPUT,
                "接口不存在：" + request.getMethod() + " " + request.getRequestURI());
    }

    /**
     * 请求方法用错了（例如该 GET 的接口用 POST 打）。
     *
     * <p>为什么必须有这一条：不加的话 {@code HttpRequestMethodNotSupportedException} 会掉进
     * {@link #handleUnexpected} 兜底，返回 <b>500 INTERNAL</b> —— 明明是我们文档没写清、
     * 或者前端手滑，却说"服务开小差了"，排查方向直接被带偏（我们在 T-A-05 验收时就踩过一次）。</p>
     *
     * <p>为什么 code 复用 {@code INVALID_INPUT} 而不新增错误码：契约的错误码表只有 6 个，
     * 加第七个要全员同步前端和文档，收益不抵成本。这和"未知路径 404 复用 INVALID_INPUT"是同一口径 ——
     * <b>状态码表达 HTTP 语义（405 方法不对），code 字段表达业务分类（入参问题）</b>。</p>
     *
     * @param exception 方法不支持异常
     * @param request   当前请求
     * @return 405 + INVALID_INPUT
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiError> handleMethodNotSupported(HttpRequestMethodNotSupportedException exception,
                                                             HttpServletRequest request) {
        log.warn("请求方法不支持 {} {} -> {}", request.getMethod(), request.getRequestURI(),
                exception.getMessage());
        return buildError(HttpStatus.METHOD_NOT_ALLOWED, CODE_INVALID_INPUT,
                "该接口不支持 " + request.getMethod() + " 请求，请查看 /docs 获取正确的调用方式");
    }

    /**
     * 上传文件超过容器限制（{@code spring.servlet.multipart.max-file-size}）。
     *
     * <p>为什么要单独处理：这个异常是 Servlet 容器在<b>解析表单之前</b>就抛出来的，
     * 业务层的"音频不能超过 10MB"那条校验根本轮不到执行。不接住的话它会掉进
     * {@link #handleUnexpected} 变成 500 —— 用户只是在录了一段特别长的语音，却被告诉"服务开小差了"。</p>
     *
     * @param exception 上传超限异常
     * @param request   当前请求
     * @return 400 INVALID_INPUT
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiError> handleUploadTooLarge(MaxUploadSizeExceededException exception,
                                                        HttpServletRequest request) {
        log.warn("上传文件过大 {} {} -> {}", request.getMethod(), request.getRequestURI(),
                exception.getMessage());
        return buildError(HttpStatus.BAD_REQUEST, CODE_INVALID_INPUT,
                "上传文件过大：音频不能超过 10MB（约 5 分钟），请录短一点或改用文字作答");
    }

    /**
     * 兜底：任何没被上面接住的异常。
     *
     * <p><b>铁律</b>：这里把完整堆栈写进服务端日志（方便我们排查），
     * 但返回给前端的只有一句固定中文，绝不包含类名、堆栈、SQL、文件路径。</p>
     *
     * @param exception 未预料的异常
     * @param request   当前请求
     * @return 500 INTERNAL
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(Exception exception, HttpServletRequest request) {
        log.error("未捕获异常 {} {}", request.getMethod(), request.getRequestURI(), exception);
        return buildError(HttpStatus.INTERNAL_SERVER_ERROR, CODE_INTERNAL, "服务开小差了，请稍后重试");
    }

    /**
     * 组装统一错误响应。
     *
     * @param status  HTTP 状态码
     * @param code    错误码
     * @param message 中文提示语
     * @return 带状态码的响应实体
     */
    private ResponseEntity<ApiError> buildError(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(ApiError.of(code, message));
    }
}
