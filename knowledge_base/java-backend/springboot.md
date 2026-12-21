---
title: Spring Boot 启动流程与自动配置
position: java-backend
topic: Spring Boot
tags: [Spring, 自动配置, 启动流程]
difficulty: 2
source: 团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档
---

## 核心概念

Spring Boot 通过 @SpringBootApplication 组合了 @SpringBootConfiguration、@EnableAutoConfiguration 和 @ComponentScan，简化配置。

自动配置核心是 @EnableAutoConfiguration，Spring Boot 2.7 之后它从 AutoConfiguration.imports 文件读取自动配置类，老版本才走 spring.factories，再靠 @Conditional 系列注解按条件决定是否生效。

启动流程大致是创建 SpringApplication、准备环境、创建并刷新上下文、执行 runners。刷新上下文时会实例化单例 Bean。

配置文件支持 application.properties 和 application.yml，可用 profile 区分环境，@ConfigurationProperties 把配置绑定到对象。

## 校招常见提问

- Spring Boot 自动配置原理？
- 启动流程是怎样的？
- 如何自定义一个 starter？
- profile 怎么切换环境？
- @Conditional 有哪些常用注解？

## 答题要点

- SpringBootApplication 组合了三个核心注解
- EnableAutoConfiguration 开启自动配置
- 读取 imports 文件加载自动配置类
- ConditionalOnClass 按类是否存在决定生效
- ConditionalOnMissingBean 允许用户自定义覆盖
- 自动配置类按需加载，不是全部生效
- 启动会准备环境并刷新 ApplicationContext
- 配置可用 yml 和 profile 区分环境
- ConfigurationProperties 绑定配置到对象
- exclude 可排除不需要的自动配置

## 优秀回答范例

自动配置的入口是 @EnableAutoConfiguration，2.7 之后它从 AutoConfiguration.imports 文件读取自动配置类，老版本才走 spring.factories。这些类上有条件注解，比如 @ConditionalOnClass 判断类路径有没有相关类，@ConditionalOnMissingBean 判断用户有没有自己定义同名 Bean，满足条件才生效。所以引一个依赖就自动配好了，想覆盖就自己定义 Bean。写 starter 就是按这个约定提供自动配置类和 imports 文件。

## 常见错误回答

- 说自动配置是把所有配置类都加载进来
- 认为用户 Bean 无法覆盖自动配置
- 把 profile 说成只能写代码切换
- 不知道 exclude 可以排除自动配置
- 把 spring.factories 当成新版自动配置入口
