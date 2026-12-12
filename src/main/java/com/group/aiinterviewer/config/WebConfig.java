package com.group.aiinterviewer.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 跨域（CORS）配置。
 *
 * <p>解决的问题：同学 C 用 VSCode Live Server 打开页面时，地址是 http://127.0.0.1:5500，
 * 而后端是 http://localhost:8080 —— 端口不同，浏览器就认为这是"跨域"，
 * 默认会拦截前端发的请求。这里显式告诉浏览器"后端允许任何来源访问"。</p>
 *
 * <p>P1 阶段为了联调方便直接放开所有来源（allowedOrigins("*")）；
 * 本项目不涉及登录态和 Cookie，所以不存在"任意站点盗用凭证"的风险。
 * 如果以后要收紧，把 "*" 换成具体前端地址即可。</p>
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    /**
     * 注册全局跨域规则。
     *
     * @param registry Spring MVC 提供的 CORS 规则注册器
     */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOrigins("*")
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                // 预检请求（OPTIONS）结果缓存 1 小时，减少浏览器重复预检
                .maxAge(3600);
    }
}
