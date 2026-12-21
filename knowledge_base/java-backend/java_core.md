---
title: Java 基础语法与集合
position: java-backend
topic: Java 基础
tags: [Java 基础, 集合, HashMap, 面试]
difficulty: 2
source: 团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档
---

## 核心概念

Java 是强类型语言，基本类型有八种，对应包装类型，装箱拆箱由编译器完成。集合框架分为 Collection 和 Map 两大体系，List 有序可重复，Set 不重复，Map 存键值对。

List 常用 ArrayList 和 LinkedList。ArrayList 底层是动态数组，随机访问快，增删慢；LinkedList 底层双向链表，增删快，查找慢。

HashMap 在 JDK8 底层是数组加链表，链表过长会转红黑树，默认容量 16，负载因子 0.75，扩容为两倍。ConcurrentHashMap 用分段思想加 CAS 保证并发安全。

== 比较基本类型的值或引用类型的地址；equals 默认比地址，String 等类重写后比内容。重写 equals 必须同时重写 hashCode。

## 校招常见提问

- HashMap 的底层结构和扩容过程是怎样的？
- ArrayList 和 LinkedList 怎么选？
- == 和 equals 有什么区别？
- String 为什么不可变？
- 接口和抽象类有什么区别？

## 答题要点

- Java 有八种基本类型，包装类型由自动装箱转换
- ArrayList 底层数组，随机访问 O(1)
- LinkedList 底层链表，头尾增删快
- HashMap 默认容量 16 负载因子 0.75
- 链表节点超过 8 且容量大于 64 转红黑树
- HashMap 扩容为原来两倍并重排节点
- 重写 equals 必须同时重写 hashCode
- String 不可变，利于缓存哈希值和线程安全
- StringBuilder 可变但非线程安全
- 泛型在编译期检查，运行时会擦除

## 优秀回答范例

我一般从底层结构讲 HashMap：JDK8 里是数组加链表，key 先算 hash 定位到桶，冲突了就挂成链表，节点超过 8 个且容量大于 64 会转红黑树避免查询退化。默认容量 16，负载因子 0.75，用到 12 个就扩容成两倍，每个节点重新算位置。面试官如果追问为什么是 0.75，我会说这是空间和时间成本的折中，太大会浪费空间，太小会频繁扩容。

## 常见错误回答

- 说 HashMap 线程安全，其实它是非线程安全的
- 把 == 和 equals 混为一谈
- 说 String 底层可以修改内容
- 不知道泛型擦除，认为运行时能拿到泛型类型
