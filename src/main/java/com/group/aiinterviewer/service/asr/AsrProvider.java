package com.group.aiinterviewer.service.asr;

import com.group.aiinterviewer.common.AsrUnavailableError;
import java.nio.file.Path;
import org.springframework.stereotype.Component;

/**
 * 语音识别厂商调用的<b>插口</b>（还不接真厂商）。
 *
 * <p>为什么要先留一个接口：厂商还没定（阿里云百炼 / 腾讯云都在候选），
 * 现在就把 URL、鉴权、JSON 结构写死，等真 Key 到手十有八九要重写一遍。
 * 所以这次只定"输入是 16kHz 单声道 WAV 的本地路径、输出是一段中文文本"这个契约，
 * 真实现（{@code HttpAsrProvider} 之类）以后加一个类就能接上，上层 {@code AsrService} 一行都不用改。</p>
 */
public interface AsrProvider {

    /**
     * 识别一段 16kHz 单声道 WAV 里的语音。
     *
     * @param wav16kMono 已经转码好的 WAV 文件路径（调用方负责删除临时文件）
     * @return 识别出的文本；识别不出内容时返回空串（不要返回 null）
     * @throws AsrUnavailableError 厂商未配置、调用失败、返回格式不认识等
     */
    String recognize(Path wav16kMono);
}
