package com.group.aiinterviewer.controller;

import com.group.aiinterviewer.service.AsrService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 语音识别接口：把浏览器录的一段音频转成文字。
 *
 * <p>解决的问题：学生在模拟面试里不想打字（真实面试也是说话），
 * 所以前端用 MediaRecorder 录音，把 webm 上传到这里，后端转码 + 调云端 ASR 后回一段文字，
 * 前端再把它当 {@code answer_text} 提交给作答接口 —— 对面试状态机来说，语音和打字没有区别。</p>
 *
 * <p><b>契约铁律</b>：字段名必须是 {@code audio}（前端 {@code api.js} 已经这么传），
 * 音频格式是浏览器默认的 webm；转码发生在后端，前端不用管。</p>
 */
@RestController
public class AsrController {

    private final AsrService asrService;

    /**
     * @param asrService 语音识别业务服务
     */
    public AsrController(AsrService asrService) {
        this.asrService = asrService;
    }

    /**
     * 识别上传的音频。
     *
     * <p>{@code required = false}：字段缺失时让业务层统一回 400 + 统一错误体，
     * 而不是让 Spring 抛 {@code MissingServletRequestPartException} 掉进 500 兜底。</p>
     *
     * @param audio 表单字段 audio（webm/wav 均可，后端会转码）
     * @return {"text": "...", "duration_ms": N}
     */
    @PostMapping(value = "/api/asr", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public AsrService.AsrResult asr(@RequestParam(value = "audio", required = false) MultipartFile audio) {
        return asrService.recognize(audio);
    }
}
