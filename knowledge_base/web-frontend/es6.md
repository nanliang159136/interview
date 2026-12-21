---
title: ES6+ 常用特性
position: web-frontend
topic: ES6+
tags: [ES6, Promise, let const]
difficulty: 2
source: 团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档
---

## 核心概念

let 和 const 提供块级作用域，不可重复声明，有暂时性死区；const 限制绑定不可重新赋值，但对象属性仍可改。

解构赋值、模板字符串、展开运算符、默认参数让代码更简洁；箭头函数简化写法并绑定外层 this。

Promise 和 async/await 处理异步，class 是原型的语法糖，模块化用 import/export。

Set 是不重复集合，Map 是键值集合，键可以是任意类型。

## 校招常见提问

- let const 和 var 区别？
- 箭头函数有哪些限制？
- Promise 解决了什么问题？
- Set 和 Map 有什么区别？
- 展开运算符有哪些用法？

## 答题要点

- let const 有块级作用域和暂时性死区
- const 对象属性仍可修改
- 解构赋值方便从对象数组取值
- 模板字符串用反引号和占位符
- 展开运算符用于数组对象和参数
- 箭头函数没有 this arguments 不能 new
- Promise 解决回调地狱有三种状态
- async await 是 Promise 语法糖
- class 本质是原型的语法糖
- Set 去重，Map 键可为任意类型

## 优秀回答范例

ES6 里我日常用最多的是解构、箭头函数、展开运算符和模板字符串，代码简洁很多。let 和 const 之间有块级作用域和暂时性死区，我现在基本只用 const 和 let，默认 const 需要重新赋值才用 let。箭头函数要注意它不能当构造函数、没有 arguments、也没有自己的 this。Promise 解决的是回调地狱，状态一旦改变不可逆，async await 是它的语法糖，用同步写法写异步代码。

## 常见错误回答

- 认为 const 声明的对象完全不能改
- 把箭头函数当构造函数用
- 说 Promise 有三种以上状态
- 认为 ES6 模块化是运行时加载
