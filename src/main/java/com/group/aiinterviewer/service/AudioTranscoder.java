package com.group.aiinterviewer.service;

import com.group.aiinterviewer.common.AsrUnavailableError;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 音频转码器：任意浏览器录音 → <b>16kHz 单声道 16bit PCM WAV</b>。
 *
 * <p><b>为什么必须转码</b>：浏览器 MediaRecorder 录出来的是 webm/opus，
 * 而主流云端 ASR（腾讯云一句话识别、阿里云 Paraformer）基本都不吃 webm ——
 * 它们要 wav / mp3 / m4a 一类。不转码直接转发，厂商那边会直接报"格式不支持"，
 * 而且这种错误很难看懂。所以后端统一转成 16kHz 单声道 WAV 再发出去：
 * 16kHz 是语音识别的通用采样率，单声道足够（人声只有一个通道），文件也小。</p>
 *
 * <p><b>为什么用 ProcessBuilder 调外部 ffmpeg 而不是加 Maven 依赖</b>：
 * Java 里做音频转码要么引 JAVE/ffmpeg-cli-wrapper 这类库（本质还是调 ffmpeg 二进制），
 * 要么自己解 opus —— 前者多一层依赖还不好排查，后者不现实。
 * 直接调 ffmpeg 只有一个进程开销，出错时 ffmpeg 的报错原文还能进日志，排查最快。</p>
 *
 * <p><b>隐私</b>：输入输出都放系统临时目录、文件名带 UUID，方法返回后<b>由调用方</b>在 finally 里删除。
 * 本类自己也会在失败路径上清理，绝不把音频留在磁盘上。</p>
 */
@Component
public class AudioTranscoder {

    private static final Logger log = LoggerFactory.getLogger(AudioTranscoder.class);

    /** 转码超时：15 秒。一段 5 分钟的语音转码通常 1~2 秒，15 秒足够，超时说明是坏文件或进程卡死。 */
    private static final int TRANSCODE_TIMEOUT_SECONDS = 15;

    /** 探测 ffmpeg 是否可用的超时（只在启动时跑一次）。 */
    private static final int PROBE_TIMEOUT_SECONDS = 5;

    /** 目标采样率：16kHz，语音识别通用值。 */
    private static final int TARGET_SAMPLE_RATE = 16_000;

    /** 目标声道数：1（单声道）。 */
    private static final int TARGET_CHANNELS = 1;

    /** 16bit PCM 每采样 2 字节。 */
    private static final int BYTES_PER_SAMPLE = 2;

    /** 标准 WAV 头长度（44 字节，PCM 无附加 chunk 时）。 */
    private static final int WAV_HEADER_BYTES = 44;

    /** 每秒字节数 = 采样率 × 声道数 × 每采样字节数 = 16000 × 1 × 2。 */
    private static final long BYTES_PER_SECOND =
            (long) TARGET_SAMPLE_RATE * TARGET_CHANNELS * BYTES_PER_SAMPLE;

    /** ffmpeg 缺失时给用户的说明（仍然是 503，不是 500）。 */
    static final String FFMPEG_MISSING_MESSAGE = "语音转码工具不可用，请使用文字作答";

    /** 可直接执行的 ffmpeg 命令（绝对路径，或 PATH 里的 "ffmpeg"）；{@code null} 表示确实找不到。 */
    private final String ffmpegCommand;

    /**
     * 生产用构造器：从配置取路径，再按候选位置兜底，最后试 PATH。
     *
     * <p>解析顺序（缺一个就往下试，全都没有才算"找不到"）：
     * {@code app.asr.ffmpeg-path} → {@code ./tools/ffmpeg.exe} → {@code ../tools/ffmpeg.exe} → PATH 里的 {@code ffmpeg}。
     * 为什么要试上一级目录：工作目录可能是仓库根，也可能是某个子目录（IDEA 和命令行的 cwd 经常不一样），
     * 和 {@code QuestionBankService} 处理题库路径是同一个套路。</p>
     *
     * @param configuredPath 配置的 ffmpeg 路径，默认空
     */
    @Autowired
    public AudioTranscoder(@Value("${app.asr.ffmpeg-path:}") String configuredPath) {
        this(configuredPath, List.of(Path.of("./tools/ffmpeg.exe"), Path.of("../tools/ffmpeg.exe")));
    }

    /**
     * 可注入候选列表的构造器（<b>测试用</b>：只有它能模拟"这台机器上没有 ffmpeg"）。
     *
     * <p>为什么必须是 public：冒烟测试在另一个包（{@code com.group.aiinterviewer}）里，
     * 要让"有 Key 但没 ffmpeg → 503 而不是 500"这条降级路径被<b>真实代码</b>验证，
     * 就得能构造出一个候选列表为空的实例。生产代码永远走上面那个构造器。</p>
     *
     * @param configuredPath 配置路径
     * @param candidates     额外的候选文件路径
     */
    public AudioTranscoder(String configuredPath, List<Path> candidates) {
        this.ffmpegCommand = resolveCommand(configuredPath, candidates);
        if (this.ffmpegCommand == null) {
            // 关键：找不到 ffmpeg 绝不能让服务启动失败。语音是"可选增强"，文字作答才是主路径
            log.warn("未找到可用的 ffmpeg，语音转码将不可用（/api/asr 会返回 503 {}）", FFMPEG_MISSING_MESSAGE);
        } else {
            log.info("音频转码器就绪：{}（目标 {}Hz / {} 声道 / WAV）",
                    this.ffmpegCommand, TARGET_SAMPLE_RATE, TARGET_CHANNELS);
        }
    }

    /**
     * @return 解析到的 ffmpeg 命令；找不到时为 null（暴露给冒烟测试和启动检查用）
     */
    public String getFfmpegCommand() {
        return ffmpegCommand;
    }

    /**
     * 转成 16kHz 单声道 WAV。
     *
     * @param input 上传落盘的原始音频文件
     * @return 转码后的 WAV 路径；<b>如果输入本身已经是 WAV，直接返回输入路径</b>（省一次进程开销）
     * @throws AsrUnavailableError ffmpeg 缺失、转码失败、转码超时
     */
    public Path transcode(Path input) {
        if (input == null || !Files.isRegularFile(input)) {
            throw new AsrUnavailableError("没有收到有效的音频文件，请重新录制");
        }
        if (isWav(input)) {
            log.debug("输入已是 WAV，跳过转码：{}", input.getFileName());
            return input;
        }
        if (ffmpegCommand == null) {
            throw new AsrUnavailableError(FFMPEG_MISSING_MESSAGE);
        }

        Path output = tempFile(".wav");
        List<String> fullCommand = List.of(
                ffmpegCommand,
                // -nostdin：ffmpeg 默认会去读标准输入（等用户敲 y/q）。我们始终是"非交互"调用方
                // （Web 请求线程里拉子进程），加上它就不会因为 stdin 不可读而卡住或提前退出。
                // 配合输出参数后面的 -y，保证"永不等待人输入"。
                "-nostdin",
                "-v", "error",
                "-i", input.toString(),
                "-ar", String.valueOf(TARGET_SAMPLE_RATE),
                "-ac", String.valueOf(TARGET_CHANNELS),
                "-f", "wav",
                output.toString(),
                "-y");
        ProcessBuilder builder = new ProcessBuilder(fullCommand);
        builder.redirectErrorStream(true);

        Process process = null;
        try {
            process = builder.start();
            boolean finished = process.waitFor(TRANSCODE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                deleteQuietly(output);
                log.warn("ffmpeg 转码超过 {} 秒，已强制结束", TRANSCODE_TIMEOUT_SECONDS);
                throw new AsrUnavailableError("语音转码超时，请改用文字作答");
            }
            String ffmpegOutput = readOutput(process.getInputStream());
            if (process.exitValue() != 0) {
                // ffmpeg 的报错原文只进日志（里面有本机路径），对用户只说人话
                log.warn("ffmpeg 转码失败（exit={}，命令={}，输入={}，输出={}）：{}",
                        process.exitValue(), String.join(" ", fullCommand), input, output, ffmpegOutput);
                deleteQuietly(output);
                throw new AsrUnavailableError("这段音频无法识别（格式可能不受支持），请重新录制或改用文字作答");
            }
            return output;
        } catch (IOException startFailure) {
            deleteQuietly(output);
            log.warn("启动 ffmpeg 失败：{}", startFailure.toString());
            throw new AsrUnavailableError(FFMPEG_MISSING_MESSAGE, startFailure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            if (process != null) {
                process.destroyForcibly();
            }
            deleteQuietly(output);
            throw new AsrUnavailableError("语音转码被中断，请改用文字作答");
        }
    }

    /**
     * 从 WAV 头算音频时长（毫秒）。
     *
     * <p>公式：{@code (文件字节数 - 44) / (16000 × 1 × 2) × 1000}。
     * 直接用文件大小而不是解析 chunk，是因为我们自己转出来的就是"44 字节头 + 纯 PCM 数据"，
     * 没有附加 chunk，算出来的值足够准（误差 < 1ms）。</p>
     *
     * @param wav 16kHz 单声道 WAV
     * @return 毫秒数；文件读不了时回退 0（响应里的 duration_ms 不接受异常）
     */
    public long wavDurationMs(Path wav) {
        if (wav == null || !Files.isRegularFile(wav)) {
            return 0L;
        }
        try {
            long size = Files.size(wav);
            long dataBytes = Math.max(0L, size - WAV_HEADER_BYTES);
            return dataBytes * 1000L / BYTES_PER_SECOND;
        } catch (IOException sizeFailure) {
            log.warn("读取 WAV 大小失败，duration_ms 回退 0：{}", sizeFailure.toString());
            return 0L;
        }
    }

    // ==========================================================
    // 内部实现
    // ==========================================================

    /**
     * 按"配置 → 候选文件 → PATH"的顺序解析 ffmpeg 命令。
     *
     * @param configured 配置路径
     * @param candidates 候选文件
     * @return 可执行的命令路径；全都没有时返回 null
     */
    private static String resolveCommand(String configured, List<Path> candidates) {
        if (configured != null && !configured.isBlank()) {
            Path path = Path.of(configured.trim());
            if (Files.isRegularFile(path)) {
                return path.toAbsolutePath().normalize().toString();
            }
            log.warn("app.asr.ffmpeg-path 指向的文件不存在，继续尝试其它位置：{}", configured);
        }
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath().normalize().toString();
            }
        }
        // 最后试 PATH：能跑通 -version 才算真的可用（否则等于把"找不到"拖到用户点语音时才暴露）
        if (probe("ffmpeg")) {
            return "ffmpeg";
        }
        return null;
    }

    /**
     * 试跑 {@code ffmpeg -version}，用来判断 PATH 里到底有没有可用的 ffmpeg。
     *
     * @param command 命令名
     * @return true 表示能跑
     */
    private static boolean probe(String command) {
        try {
            Process process = new ProcessBuilder(command, "-version")
                    .redirectErrorStream(true)
                    .start();
            if (!process.waitFor(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return false;
            }
            return process.exitValue() == 0;
        } catch (IOException notFound) {
            return false;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * 判断文件是不是 WAV（看 RIFF/WAVE 魔数，比看扩展名可靠 —— 扩展名可以被随便改）。
     *
     * @param file 文件
     * @return true 表示是 WAV
     */
    private static boolean isWav(Path file) {
        byte[] header = new byte[12];
        try (InputStream stream = Files.newInputStream(file)) {
            int read = stream.read(header);
            if (read < 12) {
                return false;
            }
        } catch (IOException readFailure) {
            return false;
        }
        return header[0] == 'R' && header[1] == 'I' && header[2] == 'F' && header[3] == 'F'
                && header[8] == 'W' && header[9] == 'A' && header[10] == 'V' && header[11] == 'E';
    }

    /**
     * 读进程输出（{@code -v error} 时内容很少，直接读完即可；只用于写日志）。
     *
     * @param stream 进程输出流
     * @return 文本
     */
    private static String readOutput(InputStream stream) {
        try (InputStream input = stream) {
            String text = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
            return text.length() <= 500 ? text : text.substring(0, 500) + "…";
        } catch (IOException readFailure) {
            return "(读取 ffmpeg 输出失败)";
        }
    }

    /**
     * 在系统临时目录里造一个唯一的空文件路径。
     *
     * @param suffix 后缀（含点）
     * @return 路径
     */
    private static Path tempFile(String suffix) {
        return Path.of(System.getProperty("java.io.tmpdir"),
                "ai-interviewer-" + UUID.randomUUID().toString().replace("-", "") + suffix);
    }

    /**
     * 安静地删文件（临时文件删不掉不值得让请求失败）。
     *
     * @param file 文件，可为 null
     */
    static void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            log.debug("临时文件删除失败（不影响结果）：{}", file);
        }
    }

    /**
     * @return 每秒字节数（供单测核对时长公式）
     */
    static long bytesPerSecond() {
        return BYTES_PER_SECOND;
    }

    /**
     * @param seconds 秒
     * @return 一位小数的秒数文本（日志用，避免 3.0000000001 这种）
     */
    static String formatSeconds(double seconds) {
        return String.format(Locale.ROOT, "%.1f", seconds);
    }
}
