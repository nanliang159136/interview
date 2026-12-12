---
title: HashMap 与 ConcurrentHashMap
position: java-backend
topic: Java 集合与并发
tags: [集合, 并发, 线程安全]
difficulty: 2
source: JDK 17 源码 + 牛客网面经整理
---

# HashMap 与 ConcurrentHashMap

这道题几乎是 Java 后端一面必问的第一题。面试官不是想听你背"一个线程安全一个不安全"，
而是想看你能不能顺着它讲到数据结构、扩容、并发控制三层。
下面按"能讲 30 秒"的粒度整理，答完基础区别后主动往并发和扩容上延伸，分数会明显不一样。

## 核心概念

HashMap 是数组 + 链表 + 红黑树的哈希表：key 的 hash 值扰动后取模定位桶，
同一个桶内元素少时用链表（尾插），链表长度到 8 且数组长度到 64 时转红黑树，查询从 O(n) 降到 O(log n)。
它默认容量 16、负载因子 0.75，元素数超过"容量 × 负载因子"就扩容为两倍，
扩容时因为容量是 2 的幂，元素只需看 hash 的高一位决定留在原位还是移动"原位置 + 旧容量"，不需要重新取模。
ConcurrentHashMap 在 JDK 8 之后放弃了 JDK 7 的分段锁（Segment），改成
**CAS 插入空桶 + synchronized 锁单个桶头节点**：锁的粒度是"一个桶"，冲突少的时候几乎无锁，
并发度随桶数量线性提升；同时用 baseCount + CounterCell 分散计数，避免 size() 成为热点。

## 校招常见提问

- HashMap 和 ConcurrentHashMap 的区别？
- HashMap 为什么线程不安全，会出现什么问题？
- 为什么 JDK 8 放弃分段锁改用 CAS + synchronized？

## 答题要点

- 线程安全 → HashMap 完全不加锁，并发 put 可能丢数据、也可能在扩容时形成环形链表；
  ConcurrentHashMap 用 CAS + synchronized 保证线程安全，读操作不加锁所以并发读性能更好。
- 锁粒度 → JDK 7 是分段锁（Segment，锁一段多个桶），JDK 8 改成锁单个桶的头节点，
  粒度更细、并发度更高，也省掉了 Segment 继承 ReentrantLock 带来的内存开销。
- 扩容机制 → HashMap 扩容两倍、单线程 rehash，扩容期间并发写会读到不一致的中间态；
  ConcurrentHashMap 支持多线程协同迁移（transfer），扩容时老桶放 ForwardingNode 让读线程帮忙搬运。
- 使用场景 → 单线程或方法内局部变量用 HashMap；多线程共享且读多写少用 ConcurrentHashMap；
  需要对整个 map 做原子复合操作时，ConcurrentHashMap 只保证单次操作原子，复合操作仍要自己加锁。
- null 处理 → HashMap 允许一个 null key；ConcurrentHashMap 不允许 null key/value，
  因为并发场景下"get 返回 null"无法区分"不存在"和"存的就是 null"。

## 优秀回答范例

最核心的区别是线程安全和锁粒度。HashMap 不加锁，多线程 put 会丢数据，
JDK 7 甚至能在扩容时把链表弄成环，导致 get 死循环。ConcurrentHashMap 在 JDK 8 里的做法是：
往空桶插第一个元素用 CAS，桶里已经有元素就 synchronized 锁这个桶的头节点，
所以锁的粒度是一个桶而不是整张表，并发度基本等于桶的数量。
它也不允许 null 值，因为并发下 get 拿到 null 分不清是没找到还是值本身为空。
扩容上它支持多线程一起搬运，比 HashMap 的单线程 rehash 更适合高并发。

## 常见错误回答

- 只答"一个线程安全一个不安全"，讲不出 CAS 和 synchronized 分别用在哪
- 说 ConcurrentHashMap 是"给整个方法加 synchronized"或者还在讲 JDK 7 的分段锁
- 说"ConcurrentHashMap 是绝对线程安全的"，忽略复合操作的原子性问题
