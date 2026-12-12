package com.group.aiinterviewer.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 给所有 {@code /api/*} 响应加上"禁止缓存"的响应头。
 *
 * <p><b>解决什么问题：</b>浏览器对没有 {@code Cache-Control} 的 GET 响应会做启发式缓存。
 * 实测踩过两个坑：</p>
 * <ol>
 *   <li>首页状态条调 {@code /api/ping} 拿到的 {@code llm_ok:false}（当时是探活误报）被缓存住，
 *       修好之后页面还一直显示「AI 服务异常」，必须按 Ctrl+F5 强刷才正常；</li>
 *   <li>连着做几场面试，报告页显示的却是上一场的数据，同样是缓存命中旧响应。</li>
 * </ol>
 *
 * <p><b>为什么放在后端而不是前端：</b>前端逐个 {@code fetch} 加 {@code cache:"no-store"} 也能解决，
 * 但那要依赖每个调用点都记得写。放在这里一次性覆盖全部接口，Swagger 里点着测也不会被缓存干扰。</p>
 *
 * <p><b>为什么只对 {@code /api/} 生效：</b>静态页面（html/css/js）恰恰应该被缓存，
 * 否则每次刷新都要重新下载，反而变慢。所以这里只拦接口，不碰静态资源。</p>
 *
 * <p>顺带说明：本项目是演示级单实例服务，没有登录态和 Cookie，
 * 加 {@code no-store} 不会有任何副作用；如果是生产环境的公共数据接口，
 * 通常会改用 {@code ETag} + 短缓存，让浏览器能条件请求。</p>
 */
@Component
public class ApiCacheControlFilter extends OncePerRequestFilter {

    /** 接口前缀：只对以它开头的请求加缓存控制。 */
    private static final String API_PREFIX = "/api/";

    /** no-store 最严格：连内存缓存都不留；后面两个是给老浏览器的兼容写法。 */
    private static final String CACHE_CONTROL_VALUE = "no-store, no-cache, must-revalidate, max-age=0";

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        // 必须在交给后续处理链之前设置：一旦响应体开始写出，header 就改不了了
        if (request.getRequestURI() != null && request.getRequestURI().startsWith(API_PREFIX)) {
            response.setHeader("Cache-Control", CACHE_CONTROL_VALUE);
            response.setHeader("Pragma", "no-cache");
            response.setDateHeader("Expires", 0L);
        }
        filterChain.doFilter(request, response);
    }
}
