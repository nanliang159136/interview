package com.group.aiinterviewer.service.asr;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.group.aiinterviewer.common.ApiException;
import com.group.aiinterviewer.common.AsrUnavailableError;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 阿里云百炼（DashScope）语音识别实现：把一段 16kHz 单声道 WAV 发过去，拿回文字。
 *
 * <p>解决的问题：{@code AsrProvider} 这个插口原来只有一个"未配置"占位实现，
 * 学生点语音按钮永远拿到 503。这个类就是真正的那个实现 ——
 * 上层 {@code AsrService}（校验、转码、20 秒总闸）一行都不用改，
 * 只把依赖从占位实现换成它。</p>
 *
 * <p><b>接口事实（已用真 Key 探通，不是抄文档）</b>：</p>
 * <ul>
 *   <li>端点：{@code POST {base-url}/api/v1/services/aigc/multimodal-generation/generation}</li>
 *   <li>鉴权：{@code Authorization: Bearer <key>}（Key 形如 {@code sk-ws-…}）</li>
 *   <li>请求体：{@code input.messages[0].content[0].audio = "data:audio/wav;base64,…"}</li>
 *   <li>成功时文字在 {@code output.choices[0].message.content[0].text}；
 *       <b>没有语音时 {@code content} 是空数组</b>（这是合法响应，不是错误）</li>
 *   <li>失败时错误码在<b>顶层</b> {@code code} / {@code message}（不在 {@code error} 里，
 *       这点和 OpenAI 兼容模式不一样，写错就会永远读不到原因）</li>
 * </ul>
 *
 * <p><b>为什么不用官方 SDK</b>：和 {@code LlmService} 同一个理由 —— SDK 版本变动风险高、
 * 零基础团队排查不动，而这里只发一次 POST，JDK 自带的 {@code HttpClient} 最短最可控。
 * 也符合任务卡的硬约束"不引新依赖"。</p>
 *
 * <p><b>隐私红线</b>：日志里永不出现 Key、Base64、音频内容、识别出的文字原文，
 * 只出现体量、时长、耗时、{@code request_id}。</p>
 */
@Component
public class QwenAsrProvider implements AsrProvider {

    private static final Logger log = LoggerFactory.getLogger(QwenAsrProvider.class);

    /** 默认模型名（百炼的语音识别专用模型）。 */
    public static final String DEFAULT_MODEL = "qwen3-asr-flash";

    /** 默认服务地址（百炼老域名，实测认这个 Key，不需要 WorkspaceId 前缀域名）。 */
    public static final String DEFAULT_BASE_URL = "https://dashscope.aliyuncs.com";

    /**
     * 接口路径（只拼在 base-url 后面，不写死完整地址）。
     *
     * <p>为什么不写死完整 URL：将来要换成
     * {@code https://{WorkspaceId}.cn-beijing.maas.aliyuncs.com} 那种带空间名的域名，
     * 或者整个换厂商，只改配置里的 base-url 就行，代码不动。</p>
     */
    private static final String API_PATH = "/api/v1/services/aigc/multimodal-generation/generation";

    /** 16kHz × 单声道 × 16bit = 每秒 32000 字节（转码器保证的格式）。 */
    private static final long AUDIO_BYTES_PER_SECOND = 16_000L * 1L * 2L;

    /**
     * 我们自己的时长闸门：<b>200 秒</b>（约 3 分 20 秒）。
     *
     * <p><b>为什么不是厂商文档写的 5 分钟</b>，这个换算答辩时要能讲清：</p>
     * <ul>
     *   <li>厂商限制是"Base64 编码后 ≤ 10MB"，而 Base64 会把字节数膨胀成 4/3；</li>
     *   <li>所以原始 WAV 最多只能有 10MB ÷ 4 × 3 = <b>7.5MB</b>；</li>
     *   <li>7.5MB ÷ 32000 字节/秒 = <b>234 秒</b>（约 3 分 54 秒）—— 这才是真正的天花板；</li>
     *   <li>234 秒离 5 分钟差得很远，而且请求体越接近上限越容易在传输/网关层被掐；</li>
     *   <li>所以取整到 <b>200 秒</b>：200 × 32000 = 6.4MB 原始 → Base64 后约 8.5MB，
     *       离 10MB 还有 1.5MB 余量，足够安全。</li>
     * </ul>
     */
    static final long MAX_AUDIO_SECONDS = 200L;

    /** 厂商硬限制：Base64 字符串 ≤ 10MB。 */
    static final long MAX_BASE64_BYTES = 10L * 1024L * 1024L;

    /** 建立 TCP 连接超时 5 秒。 */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

    /**
     * 单次请求总超时 15 秒。
     *
     * <p>为什么是 15 而不是 20：外层 {@code AsrService} 用 {@code Future.get(20s)} 兜总闸，
     * 这里必须留出 5 秒余量，否则会出现"外层已经判超时、内层还在发请求"，
     * 日志里就是一堆解释不清的 504。</p>
     */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    /** 时长超限的提示语（400，不是 503 —— 这是用户录音太长，属于入参问题）。 */
    static final String MSG_TOO_LONG = "录音太长（超过 3 分钟），请分段作答";

    /** Base64 超限的提示语（400）。 */
    static final String MSG_TOO_LARGE = "音频过大，请缩短录音";

    /** 鉴权失败（401/403）。 */
    static final String MSG_AUTH_FAILED = "语音识别服务鉴权失败，请检查 ASR_API_KEY";

    /** 限流（429）。 */
    static final String MSG_RATE_LIMITED = "语音识别服务调用过于频繁，请稍后重试";

    /** 其它一切失败（4xx/5xx/超时/网络/响应不是 JSON）。 */
    static final String MSG_UNAVAILABLE = "语音识别服务暂时不可用，请使用文字作答";

    /** 配置项：百炼 API Key（来自环境变量 ASR_API_KEY）。 */
    private final String apiKey;

    /** 配置项：模型名，默认 qwen3-asr-flash。 */
    private final String model;

    /** 配置项：服务地址，不带结尾斜杠。 */
    private final String baseUrl;

    /**
     * 配置项：是否开启 ITN（逆文本规范化）。
     *
     * <p>默认 {@code false}：ITN 会把"二零二四年"变成"2024年"、把"三块五"变成"3.5"。
     * 听着更"聪明"，但学生面试回答里最关键的是<b>他原话怎么说的</b> ——
     * 多一层变换就多一类出错的可能，而且评分要的是内容不是格式。
     * 需要时改配置即可，不用改代码。</p>
     */
    private final boolean enableItn;

    /** JDK 自带 HTTP 客户端（线程安全，全类共用一个）。 */
    private final HttpClient httpClient;

    /** JSON 序列化/反序列化（spring-boot-starter-web 已带 Jackson）。 */
    private final ObjectMapper objectMapper;

    /**
     * 构造器注入配置。
     *
     * <p>注意：<b>不</b>在这里对空 Key 抛异常。空 Key 的 503 由 {@code AsrService} 在调用前挡掉，
     * 这里如果启动就崩，整个后端会因为"语音没配"而起不来 —— 文字作答才是主路径。</p>
     *
     * @param apiKey    百炼 API Key，未配置时为空串
     * @param model     模型名
     * @param baseUrl   服务地址
     * @param enableItn 是否开启 ITN
     */
    public QwenAsrProvider(@Value("${asr.api-key:}") String apiKey,
                           @Value("${asr.model:qwen3-asr-flash}") String model,
                           @Value("${asr.base-url:https://dashscope.aliyuncs.com}") String baseUrl,
                           @Value("${asr.enable-itn:false}") boolean enableItn) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = (model == null || model.isBlank()) ? DEFAULT_MODEL : model.trim();
        this.baseUrl = normalizeBaseUrl(baseUrl);
        this.enableItn = enableItn;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
        this.objectMapper = new ObjectMapper();
        log.info("语音识别厂商就绪：百炼 {}，模型 {}，ITN={}，key={}",
                this.baseUrl, this.model, this.enableItn, maskKey(this.apiKey));
    }

    /**
     * 识别一段 16kHz 单声道 WAV。
     *
     * @param wav16kMono 已转码的 WAV（由 {@code AudioTranscoder} 产出）
     * @return 识别出的文字；<b>没有语音时返回空串</b>（不是异常 —— 学生可能只是没开口）
     * @throws ApiException 400（音频太长/太大）、503（鉴权/限流/网络/响应异常）
     */
    @Override
    public String recognize(Path wav16kMono) {
        byte[] audio = readAudio(wav16kMono);
        checkLimits(audio);

        String base64 = Base64.getEncoder().encodeToString(audio);
        String requestJson = buildRequestJson(base64);
        log.info("调用百炼语音识别：model={}，音频 {} 字节（约 {} 秒），Base64 {} 字节，key={}",
                model, audio.length, audio.length / AUDIO_BYTES_PER_SECOND, base64.length(), maskKey(apiKey));

        ApiResponse response = callApi(requestJson);
        if (response.status() == 200) {
            return parseSuccess(response.body());
        }
        throw translateFailure(response);
    }

    // ==========================================================
    // 可覆盖的 HTTP 出口（测试用）
    // ==========================================================

    /**
     * 真正发一次 HTTP 请求。
     *
     * <p>为什么单拎成一个 protected 方法而不是写死在 {@link #recognize} 里：
     * 测试要覆盖"返回空 content""返回 401""返回一堆 HTML"这些分支，
     * 用匿名子类覆盖它返回假响应即可，<b>不需要引入 mock HTTP server 之类的依赖</b>。
     * 这也让"HTTP 细节"和"业务判定"两件事在代码里分开，读起来更清楚。</p>
     *
     * @param json 请求体 JSON
     * @return 状态码 + 响应体；网络异常时 {@code status = -1}、{@code body} 是原因描述
     */
    protected ApiResponse callApi(String json) {
        HttpRequest request = HttpRequest.newBuilder(endpoint(API_PATH))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .timeout(REQUEST_TIMEOUT)
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new ApiResponse(response.statusCode(), response.body());
        } catch (HttpTimeoutException timeout) {
            log.warn("百炼语音识别请求超时（{} 秒）：{}", REQUEST_TIMEOUT.toSeconds(), timeout.toString());
            return new ApiResponse(-1, "请求超时：" + timeout.getMessage());
        } catch (IOException network) {
            log.warn("百炼语音识别网络异常：{}", network.toString());
            return new ApiResponse(-1, "网络异常：" + network.getMessage());
        } catch (InterruptedException interrupted) {
            // 恢复中断标记，让外层的 20 秒总闸能感知到"这次是被取消掉的"
            Thread.currentThread().interrupt();
            return new ApiResponse(-1, "请求被中断");
        }
    }

    /**
     * 一次 HTTP 调用的结果。
     *
     * @param status HTTP 状态码；<b>-1 表示连请求都没发出去</b>（超时/网络/中断）
     * @param body   响应体原文（-1 时是原因描述，只用于日志）
     */
    public record ApiResponse(int status, String body) {
    }

    // ==========================================================
    // 请求前校验
    // ==========================================================

    /**
     * 读音频字节。
     *
     * @param wav 音频文件
     * @return 字节数组
     */
    private static byte[] readAudio(Path wav) {
        if (wav == null || !Files.isRegularFile(wav)) {
            throw new AsrUnavailableError("没有收到有效的音频文件，请重新录制");
        }
        try {
            return Files.readAllBytes(wav);
        } catch (IOException readFailure) {
            log.warn("读取待识别音频失败：{}", readFailure.toString());
            throw new AsrUnavailableError("音频处理失败，请改用文字作答", readFailure);
        }
    }

    /**
     * 提交前的两道闸门：时长、Base64 后体积。
     *
     * <p>顺序很讲究：<b>先查时长再查体积</b>。因为时长提示语（"分段作答"）对用户更有指导性，
     * 而体积超限基本是时长长的必然结果。反过来的话，一段 4 分钟录音会先被体积闸门拦下，
     * 用户只看到"音频过大"，不知道该录多短。</p>
     *
     * <p>两道闸门都抛 <b>400 INVALID_INPUT</b>（不是 503）：
     * 这不是"服务挂了"，而是"你给的音频超出了我们能处理的范围"，用户改一改就能过。</p>
     *
     * @param audio 音频字节
     */
    private static void checkLimits(byte[] audio) {
        long seconds = audio.length / AUDIO_BYTES_PER_SECOND;
        if (seconds > MAX_AUDIO_SECONDS) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                    MSG_TOO_LONG + "（当前约 " + seconds + " 秒，上限 " + MAX_AUDIO_SECONDS + " 秒）");
        }
        // Base64 长度按 4/3 膨胀且向上取整到 4 的倍数：(n + 2) / 3 * 4
        long base64Length = (audio.length + 2L) / 3L * 4L;
        if (base64Length > MAX_BASE64_BYTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", MSG_TOO_LARGE);
        }
    }

    // ==========================================================
    // 请求体构造
    // ==========================================================

    /**
     * 构造百炼多模态生成接口的请求体。
     *
     * <p>用 Jackson 的树模型拼 JSON 而不是字符串拼接：Base64 里虽然不含引号，
     * 但模型名/配置是外部传进来的，字符串拼接迟早会在某个特殊字符上炸掉。</p>
     *
     * @param base64 WAV 的 Base64 编码
     * @return 请求体 JSON 字符串
     */
    private String buildRequestJson(String base64) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", model);

        ObjectNode input = root.putObject("input");
        ArrayNode messages = input.putArray("messages");
        ObjectNode message = messages.addObject();
        message.put("role", "user");
        ArrayNode content = message.putArray("content");
        // 注意 "data:audio/wav;base64," 前缀不能省：厂商靠它判断音频格式
        content.addObject().put("audio", "data:audio/wav;base64," + base64);

        root.putObject("parameters")
                .putObject("asr_options")
                .put("enable_itn", enableItn);
        try {
            return objectMapper.writeValueAsString(root);
        } catch (JsonProcessingException serializeFailure) {
            // 理论上不可能（树模型序列化不会失败），但不能让编译器逼我们写个假返回值
            throw new AsrUnavailableError("语音识别请求构造失败，请使用文字作答", serializeFailure);
        }
    }

    // ==========================================================
    // 响应解析
    // ==========================================================

    /**
     * 解析 200 响应里的文字。
     *
     * <p>三种情况差别很大，必须分开处理：</p>
     * <ol>
     *   <li>{@code content} 有内容 → 拼起来返回；</li>
     *   <li>{@code content} 是<b>空数组</b> → 返回空串。这是"录到了静音/纯噪音"的合法结果，
     *       不是错误。返回 503 会让用户以为服务坏了，反而去重试；空串则提示他"没听清，再说一次"。</li>
     *   <li>响应根本不是 JSON（网关返回 HTML 错误页之类）→ 503。</li>
     * </ol>
     *
     * @param body 响应体
     * @return 识别文本（可能为空串）
     */
    private String parseSuccess(String body) {
        JsonNode root;
        try {
            root = objectMapper.readTree(body == null ? "" : body);
        } catch (JsonProcessingException notJson) {
            log.warn("百炼返回的不是 JSON（可能是网关错误页）：{}", abbreviate(body));
            throw new AsrUnavailableError(MSG_UNAVAILABLE, notJson);
        }
        if (root == null || root.isMissingNode()) {
            log.warn("百炼返回空响应体");
            throw new AsrUnavailableError(MSG_UNAVAILABLE);
        }

        String text = extractText(root);
        String requestId = root.path("request_id").asText("");
        long audioSeconds = root.path("usage").path("seconds").asLong(0L);
        String finishReason = root.path("output").path("choices").path(0)
                .path("message").path("finish_reason").asText("");

        if (text.isEmpty()) {
            // 合法但没内容：多半是静音、纯噪音、或麦克风没打开
            log.warn("未识别到文字（可能是静音或噪音）：request_id={}，usage.seconds={}，finish_reason={}",
                    requestId, audioSeconds, finishReason);
            return "";
        }
        log.info("百炼语音识别成功：request_id={}，usage.seconds={}，文本 {} 字",
                requestId, audioSeconds, text.length());
        return text;
    }

    /**
     * 从成功响应里把所有文字段拼起来。
     *
     * <p>为什么是"遍历拼接"而不是只取 {@code content[0].text}：
     * 一段较长的录音厂商可能切成多个片段返回，只取第一个会静默丢掉后半句 ——
     * 这种丢内容在面试场景里是致命的（学生说了三句，系统只看到一句）。
     * 单段时结果与 {@code content[0].text} 完全一致。</p>
     *
     * @param root 响应 JSON 根节点
     * @return 拼接后的文字；没有文字时为空串
     */
    private static String extractText(JsonNode root) {
        JsonNode content = root.path("output").path("choices").path(0).path("message").path("content");
        if (!content.isArray()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (JsonNode item : content) {
            String piece = item.path("text").asText("");
            if (!piece.isBlank()) {
                builder.append(piece);
            }
        }
        return builder.toString().trim();
    }

    /**
     * 把非 200 响应翻译成业务异常（一律 503，绝不 500）。
     *
     * @param response HTTP 结果
     * @return 待抛出的异常
     */
    private AsrUnavailableError translateFailure(ApiResponse response) {
        int status = response.status();
        String detail = failureDetail(response.body());
        log.warn("百炼语音识别失败：HTTP {}，{}", status, detail);

        if (status == 401 || status == 403) {
            return new AsrUnavailableError(MSG_AUTH_FAILED);
        }
        if (status == 429) {
            return new AsrUnavailableError(MSG_RATE_LIMITED);
        }
        return new AsrUnavailableError(MSG_UNAVAILABLE);
    }

    /**
     * 从失败响应里抽出顶层 {@code code} / {@code message} / {@code request_id}（日志用）。
     *
     * <p><b>为什么是顶层</b>：百炼的错是这样返回的 ——
     * {@code {"code":"InvalidParameter","message":"Model not exist.","request_id":"…"}}。
     * 它<b>不是</b> OpenAI 那种 {@code {"error":{"message":…}}} 形状，
     * 写成 {@code error.message} 会永远读到空字符串，排查时等于没有线索。</p>
     *
     * @param body 响应体
     * @return 一行可读的失败描述（已截断）
     */
    private String failureDetail(String body) {
        if (body == null || body.isBlank()) {
            return "(空响应体)";
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            String code = root.path("code").asText("");
            String message = root.path("message").asText("");
            String requestId = root.path("request_id").asText("");
            if (!code.isBlank() || !message.isBlank()) {
                return "code=" + code + "，message=" + message + "，request_id=" + requestId;
            }
        } catch (JsonProcessingException ignored) {
            // 不是 JSON（比如网关的 HTML 错误页）：退回打印原文，但要截断
        }
        return abbreviate(body);
    }

    // ==========================================================
    // 小工具
    // ==========================================================

    /**
     * @param path 接口路径（以 / 开头）
     * @return 完整 URI
     */
    private URI endpoint(String path) {
        return URI.create(baseUrl + path);
    }

    /**
     * 规范化 baseUrl：去空格、去结尾斜杠，空值回落到百炼默认地址。
     *
     * @param rawBaseUrl 原始配置值
     * @return 规范化后的地址（不带结尾斜杠）
     */
    private static String normalizeBaseUrl(String rawBaseUrl) {
        if (rawBaseUrl == null || rawBaseUrl.isBlank()) {
            return DEFAULT_BASE_URL;
        }
        String trimmed = rawBaseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    /**
     * Key 脱敏：只留前 6 位和后 4 位（{@code sk-ws-...AbCd}）。
     *
     * <p>日志会被截图、投屏、提交。完整 Key 出现在日志里等于把账号送人。</p>
     *
     * @param rawKey 原始 Key
     * @return 脱敏后的字符串
     */
    private static String maskKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return "(未配置)";
        }
        String trimmed = rawKey.trim();
        if (trimmed.length() <= 10) {
            return "***";
        }
        return trimmed.substring(0, 6) + "..." + trimmed.substring(trimmed.length() - 4);
    }

    /**
     * 截断长文本（日志专用，避免把一整页 HTML 灌进日志）。
     *
     * @param text 原文
     * @return 最多 300 字符
     */
    private static String abbreviate(String text) {
        if (text == null) {
            return "(null)";
        }
        String compact = text.replaceAll("\\s+", " ").trim();
        return compact.length() <= 300 ? compact : compact.substring(0, 300) + "…";
    }
}
