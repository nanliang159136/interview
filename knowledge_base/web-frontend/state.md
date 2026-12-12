---
title: 状态管理
position: web-frontend
topic: 状态管理
tags: [状态管理, Vuex, Pinia]
difficulty: 2
source: 牛客面经整理 + 官方文档
---

## 核心概念

状态管理解决多个组件共享状态的问题，避免层层传 props 和事件总线带来的混乱。

Pinia 按业务模块拆 store，state 存数据，getters 做派生，actions 封装修改和异步逻辑，调试可追踪。

全局状态只放真正跨页面共享的数据，如用户信息、岗位配置；组件内部临时状态留在组件里。

数据流单向，状态变更有统一入口，便于追踪和维护。

## 校招常见提问

- 为什么用状态管理？
- Pinia 的 state getters actions 是什么？
- 什么数据不放全局？
- Pinia 和 Vuex 区别？
- 状态管理有什么坑？

## 答题要点

- 集中管理跨组件共享状态
- 避免多层 props 层层传递
- 按业务模块拆分 store
- state 存数据 getters 做派生
- actions 封装修改和异步逻辑
- 用户信息岗位配置放全局
- 组件内部临时状态留在本地
- 状态变更有统一入口可追踪
- Pinia 比 Vuex 更简洁类型友好
- 不要什么都塞进全局状态

## 优秀回答范例

我们用 Pinia 是因为登录用户、当前岗位、面试配置这些多个页面都要用，靠 props 传太乱。按模块拆成 user、interview 几个 store，组件直接取对应 store，改状态有统一入口，调试也方便。但我不把所有数据都放进去，输入框临时内容、弹窗开关这种只在一个组件用的就留在组件内部，放进去反而让 store 臃肿。Pinia 比 Vuex 去掉了 mutations，写法更简洁，对 TS 支持更好。

## 常见错误回答

- 把组件局部状态也塞进全局
- 在组件里直接改 store 状态绕过 actions
- 认为状态管理能替代组件通信全部场景
- 所有状态都放一个巨大的 store
