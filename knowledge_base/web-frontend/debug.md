---
title: 兼容性与调试
position: web-frontend
topic: 调试与兼容性
tags: [兼容性, 调试, DevTools]
difficulty: 2
source: 团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档
---

## 核心概念

浏览器兼容问题多来自新特性的支持差异，用 caniuse 查支持情况，用 Autoprefixer 补前缀，用 Babel 和 polyfill 补齐语法和 API。

排查样式问题用 Elements 看盒模型和计算样式，脚本问题用 Sources 打断点，接口问题看 Network。

真机问题和模拟器有差异，要用真机验证，特别是移动端。

遇到只在某浏览器出现的问题，先查特性支持，再找降级方案。

## 校招常见提问

- 怎么排查样式错乱？
- Babel 能解决所有兼容问题吗？
- 移动端 1px 边框怎么处理？
- 只在某浏览器出问题怎么办？
- 调试工具有哪些？

## 答题要点

- 样式问题看 Elements 盒模型
- 脚本问题用 Sources 打断点
- 接口问题看 Network 请求响应
- caniuse 查特性支持情况
- Autoprefixer 自动加前缀
- Babel 转语法 polyfill 补 API
- 移动端 1px 可用 transform 缩放
- 真机验证补充模拟器不足
- 看 caniuse 再找降级方案
- 问题记入清单避免重复踩

## 优秀回答范例

有次页面在窄屏手机样式错乱，我先确认机型，用设备模拟复现，看盒模型发现某容器固定宽度加 padding 超出视口，改成百分比加 box-sizing border-box 就好了。调试上我用 Elements 看盒模型和计算样式，脚本用 Sources 打断点，接口看 Network。如果只在某浏览器出问题，我先查 caniuse 确认特性支持，再找 polyfill 或降级方案，并记进项目问题清单。

## 常见错误回答

- 上来就改代码不复现
- 认为 Babel 能补所有新 API
- 只信模拟器不验真机
- 不查支持情况就换写法
