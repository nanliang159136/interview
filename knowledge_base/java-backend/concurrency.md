---
title: 并发与线程池
position: java-backend
topic: 并发与线程池
tags: [并发与线程池, 线程池, synchronized, volatile]
difficulty: 2
source: 团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档
---

## 核心概念

线程是 CPU 调度的基本单位，进程是资源分配单位。Java 线程有 NEW、RUNNABLE、BLOCKED、WAITING、TIMED_WAITING、TERMINATED 六种状态。

synchronized 是 JVM 关键字，自动加锁释放锁，JDK6 后有锁升级优化；ReentrantLock 是 JDK 类，需要手动 lock/unlock，支持公平锁、可中断、多 Condition。

volatile 保证可见性和禁止指令重排序，但不保证原子性，底层靠内存屏障。i++ 不是原子操作，要用 AtomicInteger 或加锁。

线程池复用线程降低创建销毁成本，核心参数是核心线程数、最大线程数、队列、存活时间和拒绝策略。AQS 是 ReentrantLock、CountDownLatch 等同步器的底层框架。

## 校招常见提问

- 线程池的核心参数有哪些？
- synchronized 和 ReentrantLock 区别？
- volatile 能保证原子性吗？
- 什么是 AQS？
- ThreadLocal 为什么会内存泄漏？

## 答题要点

- 线程六种状态要能说全，重点是 BLOCKED 和 WAITING 区别
- synchronized 自动释放锁，ReentrantLock 需手动 unlock
- ReentrantLock 支持公平锁和多个 Condition
- volatile 保证可见性与禁止重排序，不保证原子性
- i++ 分读写写三步，多线程会丢失更新
- CAS 比较并交换，是无锁原子操作但有 ABA 问题
- AQS 用 state 加 CLH 队列实现同步器
- 线程池参数：核心数、最大数、队列、存活时间、拒绝策略
- 提交顺序是先核心线程再队列再临时线程
- ThreadLocal 用弱引用 key，用完要 remove

## 优秀回答范例

我们项目导出报表用了线程池。核心线程数按 CPU 核数估，队列设了有界长度防止堆积撑爆内存，拒绝策略记录日志加提示，不能静默丢任务。提交顺序是先开核心线程，核心满了进队列，队列满了才开临时线程到最大数，再满走拒绝策略。线程安全上共享计数器换成了 AtomicInteger。面试官问我为什么不用 Executors 工厂方法，我说因为默认队列无界，可能堆积大量任务导致 OOM，所以我显式用 ThreadPoolExecutor 构造。

## 常见错误回答

- 认为 volatile 可以保证 i++ 的原子性
- 说 Executors 创建线程池没有任何问题
- lock 之后忘记在 finally 里 unlock
- 把 sleep 和 wait 的锁释放行为说反
