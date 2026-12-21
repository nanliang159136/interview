---
title: HTTP 与缓存
position: web-frontend
topic: HTTP 与缓存
tags: [网络与缓存, HTTP, 缓存]
difficulty: 2
source: 团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档
---

## 核心概念

HTTP 状态码按首位分五类：1xx 信息、2xx 成功、3xx 重定向、4xx 客户端错误、5xx 服务端错误。

强缓存用 Cache-Control 的 max-age，缓存有效不发请求；协商缓存用 ETag/If-None-Match 和 Last-Modified/If-Modified-Since，未变更返回 304。

HTTPS 在 HTTP 和 TCP 之间加 TLS 层做加密和身份认证。HTTP/2 支持多路复用、头部压缩和服务器推送。

带 hash 的静态资源适合长强缓存，HTML 入口用协商缓存便于更新。

## 校招常见提问

- 状态码怎么分类？
- 缓存策略怎么选？
- ETag 为什么更精确？
- HTTPS 和 HTTP/2 有什么改进？

## 答题要点

- HTTP 缓存分强缓存和协商缓存两种
- 强缓存有效时不发请求直接用本地副本
- 协商缓存要发请求向服务器验证资源
- 304 表示协商缓存命中资源未变
- Cache-Control 优先级高于 Expires
- ETag 是资源唯一标识比 Last-Modified 更精确
- Last-Modified 精度只到秒
- HTTPS 在 HTTP 基础上加 TLS 加密和认证
- HTTP/2 靠多路复用解决队头阻塞
- 带 hash 资源可长缓存入口页用协商缓存

## 优秀回答范例

缓存分强缓存和协商缓存。强缓存看 Cache-Control 的 max-age，没过期直接用本地副本，不发请求。过期后进入协商缓存，浏览器带 If-None-Match 或 If-Modified-Since 去问服务器，没变就返回 304 继续用本地的。ETag 是资源唯一标识，比 Last-Modified 更精确，能识别一秒内多次修改。实际配置上，带 hash 的静态资源设很长的强缓存，HTML 入口用协商缓存，这样更新和缓存两不误。

## 常见错误回答

- 把 401 和 403 混为一谈
- 认为 304 会重新传输 body
- 说加密只是换了个端口号
- 认为强缓存每次都发请求
