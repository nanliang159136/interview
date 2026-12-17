package com.group.aiinterviewer.controller;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.group.aiinterviewer.model.Report;
import com.group.aiinterviewer.service.InterviewService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 面试会话相关接口：创建会话、取当前题、提交作答。
 *
 * <p>解决的问题：本类只做三件事 —— 收请求、交给 {@code InterviewService}、把结果转成 JSON。
 * 它<b>不</b>包含任何业务判断（抽题、追问、结束都在 Service 里）。
 * 这样分工的好处：路由层很薄，看接口契约对字段时只需要看这一个文件；
 * 业务逻辑要改时也不会碰到 HTTP 相关代码。</p>
 *
 * <p>参数校验用 {@code @Valid + @NotBlank}：字段为空会抛 MethodArgumentNotValidException，
 * 由 {@code GlobalExceptionHandler} 统一转成 400 + INVALID_INPUT，控制器里不用写 if 判空。</p>
 */
@RestController
public class SessionController {

    private final InterviewService interviewService;

    /**
     * @param interviewService 面试流程状态机
     */
    public SessionController(InterviewService interviewService) {
        this.interviewService = interviewService;
    }

    /**
     * 创建一场模拟面试。
     *
     * @param request 请求体 {"position_id":"java-backend"}
     * @return {"session_id":"a1b2c3d4","position_id":"java-backend","total_questions":8}
     */
    @PostMapping("/api/session")
    public InterviewService.CreateSessionResult createSession(@Valid @RequestBody CreateSessionRequest request) {
        return interviewService.createSession(request.positionId());
    }

    /**
     * 取当前题（幂等：刷新页面不会跳题）。
     *
     * @param sessionId 会话 id（路径参数，契约里叫 session_id）
     * @return {"qid","question","type","round","is_follow_up","index","total"}
     */
    @GetMapping("/api/session/{session_id}/question")
    public InterviewService.QuestionView currentQuestion(
            @PathVariable("session_id") String sessionId) {
        return interviewService.currentQuestion(sessionId);
    }

    /**
     * 提交一次作答，拿到点评与下一步动作。
     *
     * @param sessionId 会话 id
     * @param request   请求体 {"qid":"JB-T-001","answer_text":"..."}
     * @return {"feedback","next","follow_up_text","question"}
     */
    @PostMapping("/api/session/{session_id}/answer")
    public InterviewService.AnswerResult answer(
            @PathVariable("session_id") String sessionId,
            @Valid @RequestBody AnswerRequest request) {
        return interviewService.answer(sessionId, request.qid(), request.answerText());
    }

    /**
     * 结束面试并生成报告（可能耗时几秒；幂等，重复调用返回缓存）。
     *
     * @param sessionId 会话 id
     * @return 完整报告（字段见契约 2.2 节 ⑦）
     */
    @PostMapping("/api/session/{session_id}/finish")
    public Report finish(@PathVariable("session_id") String sessionId) {
        return interviewService.finish(sessionId);
    }

    /**
     * 取报告（幂等，不会重复扣模型费用）。
     *
     * @param sessionId 会话 id
     * @return 完整报告
     */
    @GetMapping("/api/session/{session_id}/report")
    public Report report(@PathVariable("session_id") String sessionId) {
        return interviewService.getReport(sessionId);
    }

    /**
     * 创建会话的请求体。
     *
     * @param positionId 岗位 id，取值见 {@code GET /api/positions}
     */
    public record CreateSessionRequest(
            @JsonProperty("position_id")
            @NotBlank(message = "不能为空，请从 GET /api/positions 返回的岗位 id 中选择")
            String positionId) {
    }

    /**
     * 提交作答的请求体。
     *
     * @param qid        题目 id
     * @param answerText 作答文本（去掉空白后不能为空）
     */
    public record AnswerRequest(
            @JsonProperty("qid")
            @NotBlank(message = "不能为空")
            String qid,
            @JsonProperty("answer_text")
            @NotBlank(message = "不能为空，请提交作答文字")
            String answerText) {
    }
}
