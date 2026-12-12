---
title: Redis 数据结构与应用
position: java-backend
topic: Redis 数据结构
tags: [Redis, 数据结构, 缓存]
difficulty: 2
source: 牛客面经整理 + 官方文档
---

## 核心概念

Redis 五种基础数据类型：String、Hash、List、Set、ZSet。String 可做缓存和计数器，Hash 适合存对象字段，List 可做简单队列，Set 去重，ZSet 带分数可排序。

底层实现有 SDS、压缩列表、哈希表、跳表等。ZSet 用跳表实现有序范围查询，跳表靠多层索引把查找降到近似对数复杂度。

Redis 单线程处理命令，用 IO 多路复用监听多个连接，避免多线程上下文切换和锁竞争，6.0 后引入多线程处理网络 IO。

持久化有 RDB 快照和 AOF 日志，RDB 恢复快但可能丢数据，AOF 数据安全但文件大恢复慢，可混合使用。

## 校招常见提问

- Redis 有哪些数据类型？
- ZSet 底层为什么用跳表？
- Redis 为什么快？
- RDB 和 AOF 区别？
- Redis 过期删除策略？

## 答题要点

- 五种基础类型 String Hash List Set ZSet
- String 可做缓存计数器和分布式锁
- Hash 适合存对象并单字段更新
- Set 去重，可做交集并集差集
- ZSet 带分数可做排行榜和延时队列
- ZSet 底层用跳表支持范围查询
- Redis 单线程命令执行避免锁竞争
- IO 多路复用监听多个连接
- RDB 是快照恢复快可能丢数据
- AOF 记录写命令数据安全但文件大

## 优秀回答范例

面试官问 Redis 为什么快，我总结了四点：数据全在内存；命令执行用单线程避免锁和上下文切换；IO 多路复用一个线程监听多连接；底层数据结构高效，比如 zset 用跳表。要注意单线程指执行命令的线程，持久化、异步删除有后台线程，6.0 之后网络 IO 也用了多线程。问到 zset 应用我说做排行榜，分数是点赞数，用 zrevrange 取 top N，延时队列也可以用分数当时间戳。

## 常见错误回答

- 说 Redis 是完全单线程没有任何后台线程
- 把 Set 和 List 的有序性说反
- 认为 RDB 比 AOF 数据安全
- 说跳表查找是 O(n)
