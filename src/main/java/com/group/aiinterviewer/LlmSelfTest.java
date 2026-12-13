package com.group.aiinterviewer;

import com.group.aiinterviewer.common.LlmUnavailableError;
import com.group.aiinterviewer.service.LlmService;

/**
 * 大模型连通性自测入口（独立 main，不是 Spring Bean）。
 *
 * <p>解决的问题：团队要在 5 分钟内回答一个关键问题 —— "我的 Key 到底通不通？"
 * 如果每次都要启动整个 Web 服务再点接口，排查效率太低。
 * 这个类不依赖 Spring，直接用命令行跑，几秒钟就能看到答案。</p>
 *
 * <p>怎么跑（二选一，详见任务报告）：</p>
 * <pre>
 * 方式一（最简单）：在 IDEA 里右键本文件 -> Run 'LlmSelfTest.main()'
 * 方式二（命令行）：先 mvn -q -DskipTests compile，再按报告里给的 classpath 命令运行
 * </pre>
 *
 * <p>为什么不是 @Component 自启：一旦做成 Bean，每次启动服务都会自动花一次 token，
 * 而且没配 Key 时还会额外报错干扰日志。自测必须"我想跑才跑"。</p>
 */
public final class LlmSelfTest {

    /** 默认服务地址，和 application.properties 里的默认值保持一致。 */
    private static final String DEFAULT_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1";

    /** 默认模型名。 */
    private static final String DEFAULT_MODEL = "qwen-plus";

    /** 自测用的提问。 */
    private static final String SELF_TEST_QUESTION = "用一句话介绍你自己";

    /** 自测用的系统提示词。 */
    private static final String SELF_TEST_SYSTEM = "你是一名乐于助人的中文技术助手，回答简洁。";

    /**
     * 工具类不允许被实例化。
     */
    private LlmSelfTest() {
    }

    /**
     * 独立入口。
     *
     * @param args 命令行参数，本类不使用
     */
    public static void main(String[] args) {
        System.out.println("===== 大模型自测开始 =====");

        String apiKey = System.getenv("LLM_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            // 按任务卡要求：缺 Key 时只给中文提示，正常退出（退出码 0），不抛堆栈
            System.out.println("【未执行】没有检测到环境变量 LLM_API_KEY。");
            System.out.println("配置方法（任选一种）：");
            System.out.println("  1) Windows 命令行：set LLM_API_KEY=sk-你的key  然后重新运行本程序");
            System.out.println("  2) IDEA：Run -> Edit Configurations -> Environment variables 里加 LLM_API_KEY=sk-你的key");
            System.out.println("  3) 系统环境变量：Win+R 输入 sysdm.cpl -> 高级 -> 环境变量 -> 新建 LLM_API_KEY");
            System.out.println("===== 大模型自测结束（未验证连通性）=====");
            return;
        }

        String baseUrl = readEnvOrDefault("LLM_BASE_URL", DEFAULT_BASE_URL);
        String model = readEnvOrDefault("LLM_MODEL", DEFAULT_MODEL);

        System.out.println("服务地址 baseUrl = " + baseUrl);
        System.out.println("模型名称 model   = " + model);
        System.out.println("API Key        = " + maskKey(apiKey));
        System.out.println("正在请求大模型，请稍候（最长约 90 秒，含重试）……");

        LlmService llmService = new LlmService(apiKey, baseUrl, model);
        try {
            String answer = llmService.chat(SELF_TEST_SYSTEM, SELF_TEST_QUESTION);
            System.out.println("----- 模型回答 -----");
            System.out.println(answer);
            System.out.println("----- 自测成功：大模型调用链路已打通 -----");
        } catch (LlmUnavailableError unavailableError) {
            // 自测只是"体检"，失败也正常退出，把原因说清楚就行，不打印堆栈吓人
            System.out.println("【自测失败】" + unavailableError.getMessage());
            System.out.println("提示：先确认网络能打开 " + baseUrl + "，再确认 Key 没有多余空格或引号。");
        }
        System.out.println("===== 大模型自测结束 =====");
    }

    /**
     * 读环境变量，读不到就用默认值。
     *
     * @param name         环境变量名
     * @param defaultValue 默认值
     * @return 变量值或默认值
     */
    private static String readEnvOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return (value == null || value.isBlank()) ? defaultValue : value.trim();
    }

    /**
     * Key 脱敏（保留前 6 后 4），与 LlmService 里的规则一致。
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
}
