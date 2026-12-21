---
title: 浏览器渲染与性能
position: web-frontend
topic: 浏览器渲染
tags: [浏览器渲染, 重排重绘, 性能]
difficulty: 2
source: 团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档
---

## 核心概念

从输入 URL 到显示经历 DNS 解析、TCP 连接、HTTP 请求、解析 HTML 建 DOM、解析 CSS 建 CSSOM、合成渲染树、布局、绘制、合成。

重排是几何变化需重新布局，重绘只重画样式，重排一定引起重绘，代价更大。

减少重排的的办法：合并样式修改、用 DocumentFragment 批量插 DOM、读写分离、动画用 transform 和 opacity。

script 会阻塞 DOM 解析，defer 并行下载按顺序执行，async 下载完立即执行。

## 校招常见提问

- 从输入 URL 到页面显示发生了什么？
- 重排和重绘区别？
- 怎么减少重排？
- defer 和 async 区别？
- 为什么动画推荐 transform？

## 答题要点

- DNS 解析 IP 后建立 TCP 连接
- HTTPS 还有 TLS 握手
- 解析 HTML 构建 DOM 树
- 解析 CSS 生成 CSSOM 合成渲染树
- 布局计算位置尺寸再绘制合成
- 重排重新布局，重绘只重画样式
- 重排一定引起重绘代价更大
- 批量修改样式减少重排次数
- 读写布局属性要分离避免强制同步
- transform 动画可由合成线程处理

## 优秀回答范例

重排也叫回流，是几何尺寸或位置变化要重新计算布局；重绘只是颜色背景这类变化不重新布局。重排一定引起重绘，反过来不一定，所以重排代价更大。减少重排我会把多次样式修改合并成一次，比如用 class 切换；批量插 DOM 用 DocumentFragment；读写布局属性分开，不交替进行；动画尽量用 transform 和 opacity，它们能跳过重排重绘由合成线程处理。我特别留意循环里读写 DOM 交叉的情况。

## 常见错误回答

- 认为重绘一定引起重排
- 把 transform 动画说成会触发重排
- 在循环里交替读写布局属性
- 说 defer 和 async 完全一样
