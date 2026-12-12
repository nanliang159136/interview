package com.group.aiinterviewer;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * AI 模拟面试系统 —— 后端启动类。
 *
 * <p>这是整个后端的入口：运行它的 main 方法就等于把服务启动起来，默认监听 8080 端口。
 * 启动成功后可以用浏览器打开 http://localhost:8080/api/ping 检查服务是否活着。</p>
 *
 * <p>@SpringBootApplication 这一行做了三件事（答辩可以讲）：
 * 1. 自动配置：根据 pom 里引入的依赖自动装配 Tomcat、JSON 序列化等基础设施；
 * 2. 组件扫描：扫描本包及子包下所有 @RestController / @Service / @Component 类；
 * 3. 标记这是配置类。</p>
 */
@SpringBootApplication
public class AiInterviewerApplication {

    /**
     * 进程入口。
     *
     * @param args 命令行参数（本阶段用不到，保留是 Spring Boot 标准写法）
     */
    public static void main(String[] args) {
        SpringApplication.run(AiInterviewerApplication.class, args);
    }
}
