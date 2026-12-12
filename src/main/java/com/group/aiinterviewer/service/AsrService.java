package com.group.aiinterviewer.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.group.aiinterviewer.common.ApiException;
import com.group.aiinterviewer.common.AsrUnavailableError;
import com.group.aiinterviewer.service.asr.AsrProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * 语音识别业务服务：校验 → 落临时文件 → 转码 → 调厂商 → 返回文本与时长。
 *
 * <p>解决的问题：{@code POST /api/asr} 这条链路有好几处会"断"，而每一处断开的方式都不一样：
 * 没传文件、文件太大、没配 Key、本机没有 ffmpeg、厂商超时 …… 如果都让它们冒泡，
 * 前端会收到各种奇怪的状态码，用户也看不懂。所以这里把每一步都翻译成
 * <b>契约里明确写死的 400 / 503 / 504 + ASR_UNAVAILABLE</b>，并且提示语都能指导学生下一步怎么做。</p>
 *
 * <p><b>降级口径（本类的核心）</b>：</p>
 * <ul>
 *   <li>没配 Key → 503，message 逐字用契约原文"语音识别服务未配置，请使用文字作答"；</li>
 *   <li>配了 Key 但本机没有 ffmpeg（webm 转不了）→ 503"语音转码工具不可用，请使用文字作答"；</li>
 *   <li>识别超过 20 秒 → <b>504</b>（契约要求"前端最多等 20 秒"）；</li>
 *   <li>任何情况都不许抛 500 —— 语音是可选增强，文字作答永远是主路径。</li>
 * </ul>
 */
@Service
public class AsrService {

    private static final Logger log = LoggerFactory.getLogger(AsrService.class);

    /** 契约原文，一个字都不能改（前端按这句话给用户提示）。 */
    static final String NOT_CONFIGURED_MESSAGE = "语音识别服务未配置，请使用文字作答";

    /** 上传大小上限：10MB（约 5 分钟 webm/opus）。 */
    private static final long MAX_AUDIO_BYTES = 10L * 1024L * 1024L;

    /** 识别超时上限：契约要求前端最多等 20 秒。 */
    private static final long DEFAULT_TIMEOUT_MS = 20_000L;

    private final AudioTranscoder transcoder;
    private final AsrProvider provider;

    /** 语音识别 Key；空 = 没配置（这时直接 503，不浪费一次转码）。 */
    private final String apiKey;

    /** 识别超时（毫秒），来自 asr.timeout-ms，默认 20000。 */
    private final long timeoutMs;

    /**
     * 跑厂商调用的线程池：单线程 + 守护线程。
     *
     * <p>为什么要单独开线程：厂商 SDK 多半是阻塞调用，且不一定支持超时中断。
     * 只有把调用丢到别的线程再用 {@code Future.get(20s)} 卡住，才能真的做到"20 秒必须返回"，
     * 而不是"调完之后发现超时了"。守护线程保证它不会挡住 JVM 退出。</p>
     */
    private final ExecutorService recognizer = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "asr-recognizer");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * @param transcoder  转码器（任意音频 → 16kHz 单声道 WAV）
     * @param provider    厂商调用插口（现在只有一个"未配置"占位实现）
     * @param apiKey      语音识别 Key，来自 asr.api-key
     * @param timeoutMs   识别超时，来自 asr.timeout-ms
     */
    public AsrService(AudioTranscoder transcoder,
                      AsrProvider provider,
                      @Value("${asr.api-key:}") String apiKey,
                      @Value("${asr.timeout-ms:20000}") long timeoutMs) {
        this.transcoder = transcoder;
        this.provider = provider;
        this.apiKey = apiKey;
        this.timeoutMs = timeoutMs > 0 ? timeoutMs : DEFAULT_TIMEOUT_MS;
        if (this.apiKey == null || this.apiKey.isBlank()) {
            log.info("语音识别未配置 Key，/api/asr 将返回 503（{}）", NOT_CONFIGURED_MESSAGE);
        }
    }

    /**
     * 识别一段上传的音频。
     *
     * @param audio 表单字段 {@code audio}（浏览器 MediaRecorder 录的 webm）
     * @return 识别文本 + 音频时长
     */
    public AsrResult recognize(MultipartFile audio) {
        // ① 没传 / 空文件：这是"请求写错了"，400 最合适，提示语给出字段名，前端一看就能改
        if (audio == null || audio.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                    "请上传音频文件，表单字段名必须为 audio");
        }
        // ② 太大：先挡住，别等到 ffmpeg 或厂商那边超时才发现
        if (audio.getSize() > MAX_AUDIO_BYTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                    "音频不能超过 10MB（约 5 分钟），请录短一点或改用文字作答");
        }
        // ③ 没配 Key：直接 503，连转码都不做（省一次进程开销，也不留临时文件）
        if (apiKey == null || apiKey.isBlank()) {
            throw new AsrUnavailableError(NOT_CONFIGURED_MESSAGE);
        }

        Path input = null;
        Path wav = null;
        try {
            input = writeTemp(audio);
            long uploadKb = audio.getSize() / 1024L;
            wav = transcoder.transcode(input);
            long durationMs = transcoder.wavDurationMs(wav);

            // 转码成功就记一条：这样即使后面厂商那步失败（现在还没接厂商），
            // 也能从日志确认"webm → 16k 单声道 WAV"这段链路本身是通的
            // 只记体量/时长/临时文件名（UUID），音频内容和 base64 一律不进日志
            log.info("音频已转码：收到 {}KB，输出 16000Hz 单声道 {} 秒（{}）",
                    uploadKb, AudioTranscoder.formatSeconds(durationMs / 1000.0), wav.getFileName());

            long startedAt = System.currentTimeMillis();
            String text = recognizeWithinTimeout(wav);
            long costMs = System.currentTimeMillis() - startedAt;

            log.info("语音识别完成：识别耗时 {}ms，文本 {} 字", costMs, text == null ? 0 : text.length());
            return new AsrResult(text == null ? "" : text, durationMs);
        } catch (IOException writeFailure) {
            log.warn("音频落临时文件失败：{}", writeFailure.toString());
            throw new AsrUnavailableError("音频处理失败，请改用文字作答", writeFailure);
        } finally {
            // 音频内容绝不持久化：转码产物与原始上传都在这里删掉
            if (wav != null && !wav.equals(input)) {
                AudioTranscoder.deleteQuietly(wav);
            }
            AudioTranscoder.deleteQuietly(input);
        }
    }

    /**
     * 在 20 秒上限内调厂商识别。
     *
     * @param wav 16kHz 单声道 WAV
     * @return 识别文本
     */
    private String recognizeWithinTimeout(Path wav) {
        Callable<String> task = () -> provider.recognize(wav);
        Future<String> future = recognizer.submit(task);
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeout) {
            future.cancel(true);
            log.warn("语音识别超过 {}ms，已按契约返回 504", timeoutMs);
            throw new AsrUnavailableError(HttpStatus.GATEWAY_TIMEOUT,
                    "语音识别超时（超过 " + (timeoutMs / 1000) + " 秒），请改用文字作答");
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            // 厂商层已经翻译好的业务异常，原样往上抛（状态码和提示语都保留）。
            // 注意这里必须接 ApiException 而不是只接 AsrUnavailableError：
            // 厂商实现会抛 400 INVALID_INPUT（音频太长/太大），那是"用户改一改就能过"的入参问题；
            // 只接 503 的话它会被下面兜成"服务暂时不可用"，用户永远不知道该录短一点。
            if (cause instanceof ApiException apiError) {
                throw apiError;
            }
            log.warn("语音识别调用异常：{}", cause == null ? "(无原因)" : cause.toString());
            throw new AsrUnavailableError("语音识别服务暂时不可用，请改用文字作答", cause);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw new AsrUnavailableError("语音识别被中断，请改用文字作答");
        }
    }

    /**
     * 把上传内容写到系统临时目录（文件名带 UUID，避免并发互相覆盖）。
     *
     * @param audio 上传文件
     * @return 临时文件路径
     */
    private static Path writeTemp(MultipartFile audio) throws IOException {
        String suffix = suffixOf(audio.getOriginalFilename());
        Path target = Path.of(System.getProperty("java.io.tmpdir"),
                "ai-interviewer-upload-" + UUID.randomUUID().toString().replace("-", "") + suffix);
        Files.write(target, audio.getBytes());
        return target;
    }

    /**
     * 从原始文件名里取后缀（只保留字母数字和点，绝不相信前端传来的路径）。
     *
     * @param originalFilename 原始文件名，可为 null
     * @return 形如 ".webm" 的后缀；取不到时给 ".bin"
     */
    private static String suffixOf(String originalFilename) {
        if (originalFilename == null) {
            return ".bin";
        }
        String name = Path.of(originalFilename).getFileName().toString();
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return ".bin";
        }
        String suffix = name.substring(dot).toLowerCase(Locale.ROOT);
        return suffix.matches("\\.[a-z0-9]{1,8}") ? suffix : ".bin";
    }

    /**
     * 语音识别响应体（契约：{@code {"text": "...", "duration_ms": N}}）。
     *
     * <p><b>duration_ms 是"音频时长"，不是"服务端处理耗时"</b>。
     * 前者是录音本身有多长（用户会拿来核对"我说了 3 秒"），后者对我们毫无意义。
     * 加 {@code @JsonPropertyOrder} 是为了钉住键顺序（Jackson 改名后可能会重排，吃过一次亏）。</p>
     *
     * @param text        识别出的文本（识别不出时为空串，不返回 null）
     * @param durationMs  音频时长（毫秒），算不出时为 0
     */
    @JsonPropertyOrder({"text", "duration_ms"})
    public record AsrResult(
            @JsonProperty("text") String text,
            @JsonProperty("duration_ms") long durationMs) {
    }
}
