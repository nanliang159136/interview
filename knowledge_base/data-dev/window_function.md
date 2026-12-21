---
title: 聚合与窗口函数
position: data-dev
topic: SQL 与优化
tags: [SQL, 窗口函数, 排名]
difficulty: 2
source: 团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档
---

## 核心概念

聚合函数把多行合成一行，窗口函数在保留每行明细的同时附加计算结果，行数不减少。

窗口函数语法是函数名加 OVER 子句，OVER 里用 PARTITION BY 分组、ORDER BY 排序，可指定窗口范围。

ROW_NUMBER 给每行连续编号，RANK 并列会跳号，DENSE_RANK 并列不跳号，RANK 类常用于排名场景。

LAG 和 LEAD 能取当前行的前后行，SUM 加 OVER 能做累计，是留存和环比分析的常用手段。

取每组第一是经典用法：用 ROW_NUMBER 按组分区按时间排序算序号，外层筛选序号等于一的行。

## 校招常见提问

- 窗口函数和聚合函数区别？
- ROW_NUMBER 和 RANK 区别？
- 怎么取每组最新一条？
- 窗口函数怎么用？
- LAG 函数做什么？

## 答题要点

- 聚合函数多行合成一行明细丢失
- 窗口函数保留每行明细附加结果
- OVER里PARTITION BY定义分组
- ORDER BY定义窗口内排序
- ROW_NUMBER给连续序号不重复
- RANK并列跳号DENSE_RANK不跳
- LAG取前一行LEAD取后一行
- SUM加OVER做累计求和
- 取每组第一用序号等于一筛选
- 留存分析常用窗口函数实现

## 优秀回答范例

窗口函数和聚合函数最大的区别是行数：聚合把多行压成一行，窗口函数保留每行明细再附加计算结果。语法上用 OVER 子句，PARTITION BY 定义分组、ORDER BY 定义排序。ROW_NUMBER 给连续编号，RANK 并列跳号，DENSE_RANK 并列不跳号，排名场景按需求选。取每组最新一条是高频用法：用 ROW_NUMBER 按组分区、按时间倒序编号，外层筛序号等于一的。算环比用 LAG 取上一期值，算累计用 SUM 加 OVER。这些用子查询写很绕，用窗口函数清晰很多。

## 常见错误回答

- 把窗口函数当聚合函数用导致行数错
- RANK和DENSE_RANK跳号规则混淆
- 取每组第一不用排序直接取
- OVER里忘记PARTITION BY
