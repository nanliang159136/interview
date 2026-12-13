package com.group.aiinterviewer.controller;

import com.group.aiinterviewer.service.PositionMatchService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 简历匹配接口。
 *
 * <p><b>解决什么问题</b>：学生不确定自己该面哪个岗位时，粘一段简历/自我介绍，
 * 由 AI 判断更适合 Java 后端还是 Web 前端，给出理由，再一键开始对应岗位的面试。</p>
 *
 * <p>控制器保持极薄：校验和降级都在 {@link PositionMatchService} 里，
 * 这里只负责把请求体转给 service、把结果原样返回。</p>
 */
@RestController
public class MatchController {

    private final PositionMatchService positionMatchService;

    /**
     * @param positionMatchService 简历匹配服务
     */
    public MatchController(PositionMatchService positionMatchService) {
        this.positionMatchService = positionMatchService;
    }

    /**
     * 根据简历推荐岗位。
     *
     * <p>成功响应直接是业务对象（不包外壳）。文本为空或超长时由 service 抛 400，
     * 统一错误体由 {@code GlobalExceptionHandler} 输出中文 message。</p>
     *
     * @param request 请求体 {@code {"resume_text":"..."}}
     * @return 推荐结果
     */
    @PostMapping("/api/match")
    public PositionMatchService.MatchResult match(@RequestBody MatchRequest request) {
        return positionMatchService.match(request == null ? null : request.resumeText());
    }

    /**
     * 请求体。
     *
     * @param resumeText 简历或自我介绍文字，1~2000 字
     */
    public record MatchRequest(
            @com.fasterxml.jackson.annotation.JsonProperty("resume_text") String resumeText) {
    }
}
