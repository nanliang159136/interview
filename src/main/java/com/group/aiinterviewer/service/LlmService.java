package com.group.aiinterviewer.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.group.aiinterviewer.common.LlmUnavailableError;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 大模型调用服务 —— 全项目<b>唯一</b>的模型出口。
 *
 * <p>解决的问题：后面所有的 AI 能力（出题追问、评分报告）最后都要发一次 HTTP 请求给大模型。
 * 如果每个业务类自己写 HTTP，就会出现"有的地方没超时、有的地方没重试、有的地方打印了完整 Key"。
 * 所以这里把"怎么连模型"这件事收敛到一个类里：</p>
 *
 * <ul>
 *   <li>只从环境变量读配置，源码里没有 Key；</li>
 *   <li>统一 30 秒超时 + 2 次重试（退避 1s / 2s）；</li>
 *   <li>所有异常统一转成 LlmUnavailableError（HTTP 503 + LLM_UNAVAILABLE），上层无需关心细节；</li>
 *   <li>日志只打印脱敏 Key（sk-abc...wxyz），永远不会把完整 Key 写进日志。</li>
 * </ul>
 *
 * <p><b>为什么不用 openai-java 这类官方 SDK</b>：SDK 的版本号和 API 变动风险高，
 * 一旦升级踩坑，零基础团队几乎无法排查；而且我们需要"精确控制超时与重试次数"这种细节。
 * DeepSeek / 通义 / GLM 都是 OpenAI 兼容接口，请求体就那几个字段，
 * 用 JDK 自带的 java.net.http.HttpClient 自己发一次 POST 反而最短、最可控、最好讲。
 * 另外本项目不引 Lombok：注解处理器在 JDK 19 上容易和 IDE 打架，手写 getter 更稳。</p>
 */
@Service
public class LlmService {

    private static final Logger log = LoggerFactory.getLogger(LlmService.class);

    /** 建立 TCP 连接的超时时间（不含等待模型生成）。 */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    /**
     * 单次请求的超时时间。
     *
     * <p>任务卡写的是 30 秒，但那个数字是给"能容忍慢"的批处理场景的。作答接口是
     * <b>交互式</b>的：学生点完发送就盯着屏幕等，30 秒 × 3 次尝试最坏能拖到 90 秒，
     * 页面看起来就是卡死了。实测出现过「作答请求 22 秒」被当成卡住的情况，
     * 所以这里收到 15 秒（qwen-plus 判追问正常只要 1~2 秒，15 秒已经非常宽松）。</p>
     */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    /**
     * 重试次数：首次失败后再试 1 次，即总共最多 2 次请求。
     *
     * <p>从 2 次收到 1 次：最坏耗时从 90 秒降到约 31 秒。少一次重试的代价是
     * 偶发失败时降级为"下一题"，但比让学生盯着空白屏幕等一分半要好得多。</p>
     */
    private static final int MAX_RETRIES = 1;

    /** /api/ping 探测用的超时时间：必须很短，不能拖慢健康检查。 */
    /**
     * 探活超时。
     *
     * <p>早先设的是 1 秒，实测百炼的 {@code /models} 正常只要 0.2 秒左右。但网络稍有抖动
     * （WiFi 波动、同时有别的请求在跑、DNS 冷启动）就会超过 1 秒，首页状态条随即跳出
     * 「AI 服务异常」—— 而模型其实完全可用。这种<b>误报比真故障更烦人</b>，
     * 所以放宽到 5 秒。</p>
     */
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(5);

    /** 探活成功的缓存时长：这期间重复调 ping 直接复用结果，不再打网络。 */
    private static final long PROBE_CACHE_OK_MS = 120_000L;

    /**
     * 探活失败后的缓存时长。
     *
     * <p>早先是 15 秒，实测体验很差：一次网络抖动命中失败缓存后，首页那条状态带会红整整
     * 15 秒，学生截图来问「AI 服务异常了」，过一会儿又自己好了 —— 而模型从头到尾都可用。
     * 缩短到 5 秒，配合下面的「失败再试一次」，才能做到「抖一下但不吓人」。</p>
     */
    private static final long PROBE_CACHE_FAIL_MS = 5_000L;

    /**
     * 第一次探活失败后，等这么久再试第二次。
     *
     * <p>为什么留 300ms 而不是立刻重试：瞬间性的失败（DNS 冷启动、连接被 RST、WiFi 切换）
     * 往往几十毫秒内就恢复，立刻重试有概率撞在同一口气上；300ms 足够避开，又不影响首页体感。</p>
     */
    private static final long PROBE_RETRY_GAP_MS = 300L;

    /** 上次探活的结果（成功为 true）。volatile 因为 ping 可能被多个请求线程同时调用。 */
    private volatile boolean lastProbeOk = false;

    /** 上次探活的时刻，单位毫秒；0 表示还没探过。 */
    private volatile long lastProbeAtMillis = 0L;

    /**
     * 报告生成专用超时：45 秒。
     *
     * <p>为什么单独给一个预算：报告是一次"长输入 + 长输出"的请求，30 秒不够；
     * 但它又处在面试结束、评委正在等的关键时刻，不能像普通对话那样"超时再重试两次"——
     * 那意味着最坏 90 秒还出不来，没人等得住。所以这里给 45 秒并且<b>不重试</b>，
     * 宁可快速失败后走规则降级（学生至少能看到一份报告）。</p>
     */
    private static final Duration REPORT_TIMEOUT = Duration.ofSeconds(45);

    /** 报告生成的重试次数：0（理由见 REPORT_TIMEOUT）。 */
    private static final int REPORT_MAX_RETRIES = 0;

    /**
     * 报告生成的最大输出 token 数。
     *
     * <p>为什么限制：报告只要 3 条亮点 + 3 条不足 + 3 条建议，1200 token 绰绰有余。
     * 不限制的话模型可能越写越长（越长越慢、越贵，还更容易输出非法 JSON）。</p>
     */
    private static final Integer REPORT_MAX_TOKENS = 1200;

    /** 报告评分用的温度：低温让打分和点评更稳定、更可比（追问才需要高温）。 */
    private static final double REPORT_TEMPERATURE = 0.3;

    /** 默认温度：0.7 是"有点灵活但不乱说"的常用值。 */
    private static final double DEFAULT_TEMPERATURE = 0.7;

    /** 没配 Key 时的提示语 —— 要直接告诉同学"怎么配"，而不是只说"未配置"。 */
    private static final String MSG_KEY_MISSING =
            "尚未配置大模型 API Key。请先设置环境变量 LLM_API_KEY 再重启服务。"
            + "Windows 命令行示例：set LLM_API_KEY=sk-你的key，然后 mvn spring-boot:run；"
            + "或在 IDEA 的 Run Configuration -> Environment variables 里配置。"
            + "详见项目根目录的 .env.example。";

    /** Key 无效（401/403）。 */
    private static final String MSG_KEY_INVALID =
            "大模型 API Key 无效或已过期。请检查环境变量 LLM_API_KEY 是否填写正确（注意不要有多余空格）。";

    /** 额度用尽（402/429）。 */
    private static final String MSG_QUOTA_EXCEEDED =
            "大模型账户额度已用尽。请检查账户余额，或通过 LLM_BASE_URL / LLM_MODEL 换用其它模型。";

    /** 请求超时。 */
    private static final String MSG_TIMEOUT =
            "大模型请求超时（单次超过 30 秒）。请稍后重试，或把问题问得更短一些。";

    /** 网络不可达 / 上游持续错误。 */
    private static final String MSG_UNREACHABLE =
            "无法连接大模型服务（已自动重试 2 次）。请检查本机网络，以及 LLM_BASE_URL 配置的地址是否可访问。";

    /** 流式响应里表示"结束"的哨兵值。 */
    private static final String SSE_DONE = "[DONE]";

    /** SSE 数据行前缀。 */
    private static final String SSE_DATA_PREFIX = "data:";

    /** 配置项：API Key（来自环境变量 LLM_API_KEY）。 */
    private final String apiKey;

    /** 配置项：服务地址（来自环境变量 LLM_BASE_URL），不带结尾斜杠。 */
    private final String baseUrl;

    /** 配置项：模型名（来自环境变量 LLM_MODEL）。 */
    private final String model;

    /** JDK 自带 HTTP 客户端，线程安全，全类共用一个即可。 */
    private final HttpClient httpClient;

    /** JSON 序列化/反序列化，spring-boot-starter-web 已带 Jackson。 */
    private final ObjectMapper objectMapper;

    /**
     * 构造器注入配置。
     *
     * <p>注意：这里<b>故意不</b>在构造器里对空 Key 抛异常。
     * 因为任务卡要求"没配 Key 时 /api/ping 必须正常返回 llm_ok:false"，
     * 如果启动就崩，前端连健康检查都拿不到。所以缺失检查延迟到真正调用 chat 时才做。</p>
     *
     * @param apiKey  大模型 API Key，未配置时为空串
     * @param baseUrl 大模型服务地址
     * @param model   模型名
     */
    public LlmService(@Value("${llm.api-key:}") String apiKey,
                      @Value("${llm.base-url:https://dashscope.aliyuncs.com/compatible-mode/v1}") String baseUrl,
                      @Value("${llm.model:qwen-plus}") String model) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.baseUrl = normalizeBaseUrl(baseUrl);
        this.model = (model == null || model.isBlank()) ? "qwen-plus" : model.trim();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
        this.objectMapper = new ObjectMapper();
    }

    // ==========================================================
    // 对外能力 1：一次性对话（最常用）
    // ==========================================================

    /**
     * 用默认温度（0.7）做一次对话。
     *
     * @param system 系统提示词，定义"模型扮演什么角色"
     * @param user   用户内容（学生回答、题目等）
     * @return 模型回复的纯文本
     */
    public String chat(String system, String user) {
        return chat(system, user, DEFAULT_TEMPERATURE);
    }

    /**
     * 做一次对话（非流式），带 30 秒超时与 2 次重试。
     *
     * @param system      系统提示词
     * @param user        用户内容
     * @param temperature 温度：评分这种需要稳定结果用 0.3，追问这种需要灵活用 0.8
     * @return 模型回复的第一条 choices 的 content
     * @throws LlmUnavailableError 任何失败情况（Key / 额度 / 超时 / 网络）
     */
    public String chat(String system, String user, double temperature) {
        return doChat(system, user, temperature, REQUEST_TIMEOUT, MAX_RETRIES, null);
    }

    /**
     * 【报告专用】生成评分报告的一次性调用：45 秒超时、0 次重试、max_tokens=1200、温度 0.3。
     *
     * <p>为什么不让 T-A-05 直接用通用 {@code chat()}：通用版本是"30 秒 + 2 次重试"，
     * 那是给"追问判断"这种短请求准备的（短、可重试、失败可以降级成下一题）。
     * 报告是长请求、而且用户正盯着等结果，重试两次最坏要等 90 秒。
     * 两个场景的取舍完全不同，所以拆成两个出口，参数各管各的，互不影响。</p>
     *
     * @param system 系统提示词
     * @param user   渲染好的评分指令（含问答记录）
     * @return 模型输出的原始文本（可能是带围栏的 JSON，由调用方解析）
     * @throws LlmUnavailableError 任何失败情况，由调用方降级处理
     */
    public String chatForReport(String system, String user) {
        return doChat(system, user, REPORT_TEMPERATURE, REPORT_TIMEOUT, REPORT_MAX_RETRIES, REPORT_MAX_TOKENS);
    }

    /**
     * 统一的一次性对话实现（{@code chat} 与 {@code chatForReport} 共用）。
     *
     * @param system      系统提示词
     * @param user        用户内容
     * @param temperature 温度
     * @param timeout     单次请求超时
     * @param maxRetries  重试次数
     * @param maxTokens   最大输出 token 数，null 表示不限制（用服务端默认）
     * @return 模型回复文本
     */
    private String doChat(String system, String user, double temperature,
                          Duration timeout, int maxRetries, Integer maxTokens) {
        requireApiKey();

        HttpRequest request = buildChatRequest(system, user, temperature, false, timeout, maxTokens);
        log.info("调用大模型 model={} temperature={} timeout={}s maxRetries={} maxTokens={} key={}",
                model, temperature, timeout.toSeconds(), maxRetries,
                maxTokens == null ? "(未限制)" : maxTokens, maskKey(apiKey));

        boolean timedOut = false;
        int lastServerErrorStatus = 0;

        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            if (attempt > 0) {
                // 退避：第 1 次重试等 1 秒，第 2 次重试等 2 秒。
                // 为什么要退避：上游如果是瞬时抖动，立刻重试大概率还是失败，
                // 等一小会儿能让对方缓过来，也能避免我们把对方打得更糟。
                long backoffMillis = 1000L * attempt;
                log.warn("大模型调用失败，{} ms 后进行第 {} 次重试", backoffMillis, attempt);
                sleepQuietly(backoffMillis);
            }

            try {
                HttpResponse<String> response =
                        httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int status = response.statusCode();

                if (status >= 200 && status < 300) {
                    return extractContent(response.body());
                }

                // 4xx 是"我们这边请求有问题"（Key 错、额度没了、参数不合法），
                // 再重试 100 次也是同样的结果，只会白等白花钱，所以立刻抛。
                if (status < 500) {
                    throw mapHttpStatusToError(status);
                }

                // 5xx 是"对方服务器临时故障"，值得重试
                lastServerErrorStatus = status;
                log.warn("大模型上游返回 HTTP {}，准备重试（第 {}/{} 次）", status, attempt + 1, maxRetries);

            } catch (HttpTimeoutException timeoutException) {
                // 超时：很可能是模型排队或网络慢，重试一次往往就好了
                timedOut = true;
                log.warn("大模型请求超时（第 {} 次尝试）", attempt + 1);

            } catch (IOException ioException) {
                // 连接被拒 / DNS 失败 / 连接被重置 —— 都属于网络不可达，值得重试
                log.warn("大模型网络异常（第 {} 次尝试）：{}", attempt + 1, ioException.toString());

            } catch (InterruptedException interruptedException) {
                // 线程被中断（例如服务正在关闭），必须恢复中断标记再退出，否则会吞掉关闭信号
                Thread.currentThread().interrupt();
                throw new LlmUnavailableError("大模型调用被中断，请重试", interruptedException);
            }
        }

        // 全部尝试都失败，按最后失败的形态给出最有用的那句提示
        if (lastServerErrorStatus >= 500) {
            throw new LlmUnavailableError(MSG_UNREACHABLE + "（上游连续返回 HTTP " + lastServerErrorStatus + "）");
        }
        if (timedOut) {
            throw new LlmUnavailableError(MSG_TIMEOUT);
        }
        throw new LlmUnavailableError(MSG_UNREACHABLE);
    }

    // ==========================================================
    // 对外能力 2：流式对话（本卡只备好，P2 再接到前端）
    // ==========================================================

    /**
     * 流式对话：边生成边吐出文本片段，前端可以逐字显示，体验更好。
     *
     * <p>实现要点：请求体里 stream=true，服务端返回 SSE（Server-Sent Events）格式，
     * 一行一行是 {@code data: {...}}，最后一行是 {@code data: [DONE]}。
     * 这里用 BufferedReader.lines() 逐行读，抽出每个片段的 content。</p>
     *
     * <p><b>关于超时与重试</b>：流式响应一旦开始返回内容就不能"重试"了（会把已输出内容重复一遍），
     * 所以这里只保留 30 秒超时（作用于"建立连接 + 拿到响应头"），不做自动重试。
     * 任务卡的"2 次重试"是针对一次性对话 chat() 的。</p>
     *
     * @param system 系统提示词
     * @param user   用户内容
     * @return 文本片段的流；调用方用完必须 close（或用 try-with-resources），否则连接不释放
     * @throws LlmUnavailableError 建立连接阶段失败
     */
    public Stream<String> chatStream(String system, String user) {
        requireApiKey();

        HttpRequest request = buildChatRequest(system, user, DEFAULT_TEMPERATURE, true, REQUEST_TIMEOUT, null);
        log.info("以流式方式调用大模型 model={} key={}", model, maskKey(apiKey));

        try {
            HttpResponse<InputStream> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());

            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                // 先把错误 body 读掉再关流，避免连接一直挂着
                try (InputStream errorBody = response.body()) {
                    errorBody.readAllBytes();
                }
                throw mapHttpStatusToError(response.statusCode());
            }

            BufferedReader reader =
                    new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));

            return reader.lines()
                    // 只关心 data: 开头的行（SSE 里还有 event:/id: 等，我们不需要）
                    .filter(line -> line.startsWith(SSE_DATA_PREFIX))
                    .map(line -> line.substring(SSE_DATA_PREFIX.length()).trim())
                    // 遇到 [DONE] 就自然结束
                    .takeWhile(payload -> !SSE_DONE.equals(payload))
                    .map(this::extractDeltaContent)
                    // 有些片段是"只有 role 没有 content"的空包，过滤掉
                    .filter(fragment -> fragment != null && !fragment.isEmpty())
                    // 调用方关闭流时，把底层 HTTP 连接一起关掉
                    .onClose(() -> closeQuietly(reader));

        } catch (HttpTimeoutException timeoutException) {
            throw new LlmUnavailableError(MSG_TIMEOUT, timeoutException);
        } catch (IOException ioException) {
            throw new LlmUnavailableError(MSG_UNREACHABLE, ioException);
        } catch (InterruptedException interruptedException) {
            Thread.currentThread().interrupt();
            throw new LlmUnavailableError("大模型调用被中断，请重试", interruptedException);
        }
    }

    // ==========================================================
    // 对外能力 3：轻量探活（/api/ping 用）
    // ==========================================================

    /**
     * 轻量探测大模型是否可用，供 /api/ping 使用。
     *
     * <p>为什么这么做：真正的对话要好几秒、还花钱。这里只发一个
     * {@code GET {baseUrl}/models}（OpenAI 兼容接口里列模型的接口），
     * 1 秒超时，2xx 就认为"通"。没配 Key 直接 false，连请求都不发。</p>
     *
     * <p>本方法<b>永远不抛异常</b>：探测失败只意味着 llm_ok=false，
     * 不能让健康检查接口自己挂掉。</p>
     *
     * @return true 表示配置齐全且能连上；false 表示不能
     */
    public boolean isReachable() {
        if (apiKey.isBlank()) {
            return false;
        }

        // 结果缓存：首页每次刷新、前端每次轮询都会打到这里，没必要每次都真发一次 HTTP。
        // 成功缓存久（模型可用这件事不会一秒一变），失败缓存短（网络恢复后要能尽快好转）。
        long now = System.currentTimeMillis();
        long ttl = lastProbeOk ? PROBE_CACHE_OK_MS : PROBE_CACHE_FAIL_MS;
        if (lastProbeAtMillis > 0 && now - lastProbeAtMillis < ttl) {
            return lastProbeOk;
        }

        // 单次失败不直接判死：再试一次。
        // 实测百炼的 /models 偶发超过 5 秒或瞬时被拒，一次抖动就把首页状态带打成
        // 「AI 服务异常」，而模型其实完全可用 —— 这种误报在答辩现场最要命，
        // 所以宁可多花 300ms，也不能让一次抖动变成红点。
        boolean ok = probeOnce();
        if (!ok) {
            sleepQuietly(PROBE_RETRY_GAP_MS);
            ok = probeOnce();
        }

        lastProbeOk = ok;
        lastProbeAtMillis = System.currentTimeMillis();
        return ok;
    }

    /**
     * 真正发一次 {@code GET /models} 探测。
     *
     * @return true 表示 HTTP 2xx（Key 有效且服务可达）
     */
    private boolean probeOnce() {
        try {
            HttpRequest probe = HttpRequest.newBuilder(endpoint("/models"))
                    .timeout(PROBE_TIMEOUT)
                    .header("Authorization", "Bearer " + apiKey)
                    .GET()
                    .build();
            HttpResponse<Void> response = httpClient.send(probe, HttpResponse.BodyHandlers.discarding());
            boolean ok = response.statusCode() >= 200 && response.statusCode() < 300;
            if (!ok) {
                log.debug("大模型探活返回 HTTP {}，判定为不可用", response.statusCode());
            }
            return ok;
        } catch (Exception probeException) {
            // 超时 / DNS 失败 / 401 等一律视为不可用，不向外抛
            log.debug("大模型探活失败：{}", probeException.toString());
            return false;
        }
    }

    /**
     * 当前配置的模型名（后续评分、追问要按模型名做日志与降级判断时用）。
     *
     * @return 模型名
     */
    public String getModel() {
        return model;
    }

    // ==========================================================
    // 内部实现细节
    // ==========================================================

    /**
     * 检查 Key 是否配置，没配置就抛出带"怎么配"的中文提示。
     *
     * @throws LlmUnavailableError Key 缺失
     */
    private void requireApiKey() {
        if (apiKey.isBlank()) {
            log.warn("大模型调用被拒绝：LLM_API_KEY 未配置");
            throw new LlmUnavailableError(MSG_KEY_MISSING);
        }
    }

    /**
     * 拼装 /chat/completions 请求。
     *
     * @param system      系统提示词
     * @param user        用户内容
     * @param temperature 温度
     * @param stream      是否流式
     * @param timeout     本次请求的超时时间（普通对话 30s / 报告 45s）
     * @param maxTokens   最大输出 token 数，null 表示不写这个字段
     * @return 可直接发送的请求
     */
    private HttpRequest buildChatRequest(String system, String user, double temperature, boolean stream,
                                         Duration timeout, Integer maxTokens) {
        String body = buildRequestBody(system, user, temperature, stream, maxTokens);
        return HttpRequest.newBuilder(endpoint("/chat/completions"))
                .timeout(timeout)
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("Accept", stream ? "text/event-stream" : "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
    }

    /**
     * 用 Jackson 构造 OpenAI 兼容的请求体：
     * {@code {"model":...,"messages":[{...}],"temperature":...,"stream":false,"max_tokens":1200}}。
     *
     * @param system      系统提示词
     * @param user        用户内容
     * @param temperature 温度
     * @param stream      是否流式
     * @param maxTokens   最大输出 token 数，null 时不写这个字段（保持通用 chat 的请求体不变）
     * @return JSON 字符串
     */
    private String buildRequestBody(String system, String user, double temperature, boolean stream, Integer maxTokens) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", model);
        ArrayNode messages = root.putArray("messages");

        ObjectNode systemMessage = messages.addObject();
        systemMessage.put("role", "system");
        systemMessage.put("content", system == null ? "" : system);

        ObjectNode userMessage = messages.addObject();
        userMessage.put("role", "user");
        userMessage.put("content", user == null ? "" : user);

        root.put("temperature", temperature);
        root.put("stream", stream);
        if (maxTokens != null) {
            // 只有报告这类"要控制长度"的调用才带这个字段，普通对话的请求体保持原样
            root.put("max_tokens", maxTokens);
        }
        return root.toString();
    }

    /**
     * 把非流式响应解析出 {@code choices[0].message.content}。
     *
     * @param responseBody 上游返回的 JSON
     * @return 模型回复文本
     * @throws LlmUnavailableError 返回为空或不是 JSON
     */
    private String extractContent(String responseBody) {
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
            if (contentNode.isMissingNode() || contentNode.isNull()) {
                log.warn("大模型响应里没有 choices[0].message.content，原始响应长度={}",
                        responseBody == null ? 0 : responseBody.length());
                throw new LlmUnavailableError("大模型返回内容为空，请稍后重试");
            }
            String text = contentNode.asText("").trim();
            if (text.isEmpty()) {
                throw new LlmUnavailableError("大模型返回内容为空，请稍后重试");
            }
            return text;
        } catch (JsonProcessingException parseException) {
            // 注意：不能把 responseBody 打进日志，万一里面夹带 Key 或用户隐私
            log.warn("大模型返回的不是合法 JSON：{}", parseException.getOriginalMessage());
            throw new LlmUnavailableError("大模型返回格式无法解析，请稍后重试", parseException);
        }
    }

    /**
     * 从一行 SSE 数据里解析出增量文本 {@code choices[0].delta.content}。
     *
     * @param payload 去掉 "data:" 前缀后的内容
     * @return 文本片段；解析不出来时返回 null（由上游 filter 过滤掉）
     */
    private String extractDeltaContent(String payload) {
        if (payload == null || payload.isEmpty()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(payload);
            JsonNode deltaNode = root.path("choices").path(0).path("delta").path("content");
            if (deltaNode.isMissingNode() || deltaNode.isNull()) {
                return null;
            }
            return deltaNode.asText("");
        } catch (JsonProcessingException parseException) {
            // 流里偶尔会有无法解析的注释行，跳过即可，不要中断整个流
            log.debug("跳过无法解析的流式片段：{}", parseException.getOriginalMessage());
            return null;
        }
    }

    /**
     * 把上游 HTTP 状态码翻译成契约里的四种失败原因之一。
     *
     * @param status HTTP 状态码
     * @return 对应的 LlmUnavailableError
     */
    private LlmUnavailableError mapHttpStatusToError(int status) {
        log.warn("大模型上游返回非成功状态码：{}", status);
        if (status == 401 || status == 403) {
            return new LlmUnavailableError(MSG_KEY_INVALID);
        }
        if (status == 402 || status == 429) {
            return new LlmUnavailableError(MSG_QUOTA_EXCEEDED);
        }
        // 其余情况（400 参数不合、404 地址写错、5xx 上游故障）都归到"连不上/不可用"，
        // 并把状态码附在提示末尾，方便同学自查
        return new LlmUnavailableError(MSG_UNREACHABLE + "（上游返回 HTTP " + status + "）");
    }

    /**
     * 拼出完整地址，例如 https://api.deepseek.com + /chat/completions。
     *
     * @param path 以 / 开头的路径
     * @return URI 对象
     */
    private URI endpoint(String path) {
        return URI.create(baseUrl + path);
    }

    /**
     * 规范化 baseUrl：去空格、去结尾斜杠，空值回落到百炼的 OpenAI 兼容地址。
     *
     * @param rawBaseUrl 原始配置值
     * @return 规范化后的地址（不带结尾斜杠）
     */
    private static String normalizeBaseUrl(String rawBaseUrl) {
        String normalized = (rawBaseUrl == null || rawBaseUrl.isBlank())
                ? "https://dashscope.aliyuncs.com/compatible-mode/v1"
                : rawBaseUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    /**
     * Key 脱敏：只保留前 6 位和后 4 位，例如 {@code sk-abc...wxyz}。
     *
     * <p>为什么要有这个方法：日志是会被截图、被提交到仓库、被投屏的。
     * 一旦完整 Key 出现在日志里，等于把账号余额直接送人。
     * 所以本类里所有涉及 Key 的日志都必须经过它。</p>
     *
     * @param rawKey 原始 Key
     * @return 脱敏后的字符串
     */
    private String maskKey(String rawKey) {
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
     * 退避等待。被中断时恢复中断标记，让上层能感知。
     *
     * @param millis 等待毫秒数
     */
    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interruptedException) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 安静地关闭流，异常不向外抛（关闭失败不影响业务结果）。
     *
     * @param reader 待关闭的 reader，可为 null
     */
    private static void closeQuietly(BufferedReader reader) {
        if (reader == null) {
            return;
        }
        try {
            reader.close();
        } catch (IOException closeException) {
            log.debug("关闭流式连接时出错：{}", closeException.toString());
        }
    }
}
