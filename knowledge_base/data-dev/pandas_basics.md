---
title: pandas 数据处理基础
position: data-dev
topic: Python 数据处理
tags: [pandas, 数据处理, DataFrame]
difficulty: 2
source: 团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档
---

## 核心概念

pandas 两个核心结构是 Series 一维带索引数组和 DataFrame 二维表格，DataFrame 由多个 Series 组成。

选取数据用 loc 按标签、iloc 按位置，过滤用布尔条件，选取列用方括号加列名。

分组聚合用 groupby 加 sum、mean、count，agg 能对多列做不同聚合，reset_index 保留分组列。

多表连接用 merge 按 on 指定关键字段，how 参数控制 inner、left、right、outer 连接类型。

merge 前要确认关联键唯一，右表键重复会导致连接后行数膨胀，这是很常见的数据错误。

## 校招常见提问

- Series 和 DataFrame 什么关系？
- 怎么选取 DataFrame 的列？
- groupby 怎么用？
- merge 的 how 参数有哪些？
- merge 后行数变多是什么原因？

## 答题要点

- Series是一维带索引的数组
- DataFrame是二维表格结构
- loc按标签iloc按位置选取
- 方括号加列名选取单列
- groupby实现分组聚合
- agg对多列做不同聚合
- reset_index保留分组列
- merge按关键字段连接多表
- how有inner left right outer
- 右表键重复导致行数膨胀

## 优秀回答范例

pandas 最核心的是 Series 和 DataFrame，Series 是一维带索引的数组，DataFrame 是二维表格，由多个 Series 组成。选数据用 loc 按标签、iloc 按位置，选列用方括号加列名。分组聚合用 groupby 加 agg，能对多列做不同聚合。多表连接用 merge，how 参数控制连接类型，默认是 inner。有个坑我踩过，merge 前一定要确认右表关联键唯一，否则键重复会让连接后行数膨胀，统计结果全错。我的习惯是合并前先查一下键的唯一性。

## 常见错误回答

- loc和iloc混用搞不清标签位置
- merge前不检查键唯一性
- groupby后忘记reset_index
- 认为how默认是左连接
