---
title: Hadoop 与 Spark 基本概念
position: data-dev
topic: 大数据基础
tags: [Hadoop, Spark, 大数据]
difficulty: 2
source: 团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档
---

## 核心概念

Hadoop 提供 HDFS 分布式存储和 MapReduce 分布式计算，解决海量数据的存储和批处理问题。

HDFS 把大文件切块存到多台机器，通过副本机制保证可靠性，适合一次写入多次读取。

Spark 基于内存计算，中间结果尽量放内存避免反复落盘，比 MapReduce 快很多，适合迭代计算。

Spark 不自己提供存储，常读 HDFS 的数据做计算，两者是配合关系而非完全替代。

数据倾斜是 Spark 常见问题，少数 key 数据特别多导致个别任务很慢，可用两阶段聚合加随机前缀缓解。

## 校招常见提问

- Hadoop 解决什么问题？
- Spark 为什么比 MapReduce 快？
- Spark 会取代 Hadoop 吗？
- HDFS 是什么？
- 什么是数据倾斜怎么解决？

## 答题要点

- Hadoop提供HDFS存储和MR计算
- HDFS切块存储多副本保可靠
- MapReduce中间结果要落盘慢
- Spark基于内存计算速度快
- Spark适合多轮迭代计算
- Spark读HDFS数据两者配合
- HDFS是底层分布式存储
- 数据倾斜是少数key数据过多
- 倾斜致个别任务拖慢整体
- 两阶段聚合加随机前缀缓解

## 优秀回答范例

Hadoop 核心是两件事：HDFS 做分布式存储，把大文件切块存到多台机器、用副本保证可靠；MapReduce 做分布式计算，但中间结果要落盘所以慢。Spark 解决的是计算效率，基于内存计算、中间结果尽量放内存，比 MapReduce 快很多，尤其适合多轮迭代。Spark 不自己提供存储，通常读 HDFS 的数据来算，所以两者是配合关系，生产环境常常是 HDFS 存储加 Spark 计算。数据倾斜是 Spark 高频问题，少数 key 数据特别多会拖慢整个任务，我用两阶段聚合加随机前缀把热点打散来缓解。

## 常见错误回答

- 认为Spark完全取代Hadoop
- 把HDFS当计算引擎用
- 数据倾斜不处理硬跑
- Spark和MapReduce适用场景不分
