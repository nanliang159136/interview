---
title: 跨域与安全
position: web-frontend
topic: 跨域与安全
tags: [跨域, 安全, CORS]
difficulty: 2
source: 团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档
---

## 核心概念

同源策略要求协议、域名、端口都相同，否则浏览器拦截响应。CORS 靠服务端响应头 Access-Control-Allow-Origin 等放行。

简单请求直接发送，非简单请求会先发 OPTIONS 预检请求确认允许的方法和头。

带 cookie 的跨域要前端设 withCredentials，服务端返回具体源和 Allow-Credentials，不能用星号。

常见前端安全有 XSS、CSRF、点击劫持，XSS 靠转义和 CSP，CSRF 靠 token 和 SameSite。

## 校招常见提问

- 什么是跨域怎么解决？
- CORS 预检请求是什么？
- 带 cookie 跨域要注意什么？
- XSS 和 CSRF 区别？
- 怎么防点击劫持？

## 答题要点

- 同源要求协议域名端口都相同
- CORS 靠服务端响应头放行
- 简单请求直接发，非简单先预检
- OPTIONS 预检确认方法和自定义头
- 带 cookie 要 withCredentials
- Allow-Origin 不能是星号
- XSS 是注入恶意脚本执行
- CSRF 是冒用用户身份发请求
- XSS 用转义和 CSP 防护
- 点击劫持用 X-Frame-Options 防护

## 优秀回答范例

跨域是同源策略造成的，协议域名端口任一不同，请求发出去但响应被拦。最常用是 CORS，服务端在响应头加 Access-Control-Allow-Origin 等字段。非简单请求会先发 OPTIONS 预检，确认允许的方法和自定义头后才发真请求。如果请求要带 cookie，前端设 withCredentials，服务端要返回具体源不能用星号，还要加 Allow-Credentials。开发环境也可以用代理转发绕过跨域。

## 常见错误回答

- 认为跨域是请求发不出去
- 说 JSONP 支持 POST
- 带 cookie 时 Allow-Origin 用星号
- 把 XSS 和 CSRF 当成一回事
