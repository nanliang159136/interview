package com.group.aiinterviewer.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 请求日志过滤器。
 *
 * <p>解决的问题：答辩演示或联调时，如果前端说"请求发不出去"，只要看一眼后端控制台，
 * 就能知道请求到底有没有到后端、返回了几几几、花了多少毫秒。
 * 每个 /api/ 请求结束后打印一行，格式就是任务卡要求的：</p>
 *
 * <pre>
 * GET /api/positions 200 12ms
 * </pre>
 *
 * <p>为什么只记 /api/*：/docs 页面会加载大量 js/css 静态资源，
 * 如果把那些也打出来，控制台会被刷屏，真正有用的信息反而看不见。</p>
 *
 * <p>为什么继承 OncePerRequestFilter：保证一次请求只记一行（内部转发不会重复打印）。</p>
 */
@Component
public class RequestLogFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLogFilter.class);

    /** 只记录这个前缀的请求。 */
    private static final String API_PREFIX = "/api/";

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String uri = request.getRequestURI();

        // 非 /api/ 请求（比如 /docs 的静态资源）直接放行，不记录
        if (uri == null || !uri.startsWith(API_PREFIX)) {
            filterChain.doFilter(request, response);
            return;
        }

        long startMillis = System.currentTimeMillis();
        try {
            filterChain.doFilter(request, response);
        } finally {
            // 放在 finally 里：即使业务代码抛异常，也能记下这次请求的真实结果
            long costMillis = System.currentTimeMillis() - startMillis;
            log.info("{} {} {} {}ms", request.getMethod(), uri, response.getStatus(), costMillis);
        }
    }
}
