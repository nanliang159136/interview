---
title: Vue/React 框架原理
position: web-frontend
topic: 框架原理
tags: [框架原理, Vue, React, 响应式]
difficulty: 2
source: 团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档
---

## 核心概念

Vue2 用 Object.defineProperty 递归劫持属性，Vue3 用 Proxy 代理对象，能监听新增属性和数组下标，性能更好。

虚拟 DOM 是描述真实 DOM 的 JS 对象，状态变化生成新树，diff 比较后更新差异部分。

key 用来标识节点身份帮助复用，不要用 index 当 key，否则列表增删时状态错位。

nextTick 在 DOM 更新后执行回调，Vue 异步更新会批量去重，提高渲染效率。

## 校招常见提问

- Vue2 和 Vue3 响应式区别？
- 虚拟 DOM 和 diff 是什么？
- 为什么 key 不用 index？
- nextTick 作用是什么？
- Vue 为什么异步更新 DOM？

## 答题要点

- Vue2 用 defineProperty 逐属性劫持
- Vue3 用 Proxy 可监听新增属性
- defineProperty 监听不到数组下标
- 虚拟 DOM 用 JS 对象描述真实 DOM
- diff 同层比较找出差异更新
- key 是节点身份标识帮助复用
- 用 index 当 key 列表增删会错乱
- nextTick 在 DOM 更新后回调
- 异步更新批量去重减少渲染
- computed 缓存依赖不变的结果

## 优秀回答范例

Vue2 用 Object.defineProperty 递归劫持属性，读取收集依赖，修改通知更新，但新增属性要用 set，数组下标也监听不到。Vue3 改用 Proxy，不遍历属性，访问时按需递归，新增删除和数组下标都能拦截。虚拟 DOM 的 key 是身份标识，我强调不要用 index，因为列表中间插入删除时 index 变了会导致节点错复用，输入框内容串位，要用稳定唯一 id。

## 常见错误回答

- 说 Vue3 还是用 defineProperty
- 认为 index 当 key 没问题
- 说虚拟 DOM 一定比原生操作快
- 把 nextTick 说成立即执行
