---
title: 前端路由
position: web-frontend
topic: 前端路由
tags: [前端路由, SPA, history]
difficulty: 2
source: 团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档
---

## 核心概念

前端路由让 URL 变化对应不同视图，不重新请求整页，分 hash 模式和 history 模式。

hash 模式用 URL 的 # 部分，兼容好且不会发给服务器；history 模式用 pushState 改变地址，路径更干净但需要服务端配置回退到 index.html。

路由守卫可做登录校验和权限控制，分全局、路由独享、组件内守卫。

路由懒加载用动态 import 拆包，访问到才加载，减小首屏体积。

## 校招常见提问

- hash 和 history 模式区别？
- 前端路由原理是什么？
- 路由守卫有什么用？
- 怎么实现路由懒加载？
- SPA 刷新 404 怎么办？

## 答题要点

- hash 模式用 URL 的井号部分
- hash 变化不发给服务器兼容好
- history 用 pushState 改变地址
- history 需要服务端回退配置
- 路由变化监听并切换视图不刷新
- 全局前置守卫可做登录校验
- 路由独享守卫控制单个路由
- 动态 import 实现路由懒加载
- 懒加载减小首屏包体积
- SPA 刷新 404 要配置回退首页

## 优秀回答范例

路由有 hash 和 history 两种。hash 模式用 URL 的井号部分，变化不会发给服务器，兼容性好；history 模式用 pushState 改变地址，路径更干净，但用户直接访问或刷新时服务器要配置回退到 index.html，否则 404。我们项目用 history，部署时让 Nginx try_files 回退。路由守卫里做登录校验，没登录就重定向。路由用动态 import 懒加载，首屏只加载需要的页面。

## 常见错误回答

- 说 history 模式不需要服务端配置
- 认为 hash 变化会发给服务器
- 把路由守卫当成普通函数
- 说懒加载会让首屏包变大
