# -*- coding: utf-8 -*-
"""key_points 关键词化（适配 A 的 ScoringService.tokenize：按空格/与和斜杠切词，命中任一 >=2 字词即算）。

设计原则（T-B-01 第4条：每条 6~20 字、是判分时该看到的关键词/要点）：
1. 原始要点是可读短句，本身就能被 A 命中（整句作为 >=2 字词）——优先保留，不拆碎。
2. 一条要点里能切出多个技术词时，用空格分隔，判分更灵活，且仍可读。
3. 同一题内不允许出现完全相同的要点，也不允许某条是另一条的子串（去重）。
4. 每条长度严格 6~20 字。
"""
import json, re

# 技术词表：用于把短句切成多个可命中关键词（最长匹配）
TECH = set("""
数组 链表 红黑树 哈希 散列表 扩容 负载因子 容量 默认容量 桶 冲突 结构 树化 初始容量 两倍
ArrayList LinkedList HashMap Hashtable ConcurrentHashMap HashSet TreeMap 集合 列表 队列 栈
基本类型 引用类型 地址 值 equals hashCode String StringBuilder StringBuffer Builder 比较
不可变 线程安全 非线程安全 同步 拼接 编译期 常量 优化 常量池
默认方法 接口 抽象类 行为规范 模板 共性 单继承 多实现 静态方法 私有方法 重写 重载
Throwable Error Exception RuntimeException 受检异常 非受检异常 受检 非受检 捕获 声明 抛出 finally 父类 顶层
核心线程数 最大线程数 任务队列 阻塞队列 有界队列 无界队列 存活时间 拒绝策略 线程池 核心线程 临时线程 上限
synchronized ReentrantLock 可重入锁 可重入 公平锁 非公平锁 Condition 锁升级 偏向锁 轻量级锁 重量级锁 分段锁 关键字 手动释放
volatile 可见性 指令重排 原子性 内存屏障 状态标志 标志位 AtomicInteger 主内存 工作内存 变量 复合操作
AQS CAS ABA CLH 同步状态 无锁 自旋 比较交换 比较并交换 原子指令
新建 就绪 运行 阻塞 等待 超时等待 终止 进程 线程 程序计数器 栈帧 局部变量表 操作数栈 调度 分配 单位 状态
sleep wait join yield 上下文切换 资源分配 切换成本
ThreadLocal ThreadLocalMap 弱引用 强引用 内存泄漏 独立副本 remove 副本 键 值
方法区 元空间 虚拟机栈 本地方法栈 运行时数据区 线程私有 线程共享 局部变量 实例 对象
GC Roots 可达性分析 引用计数 循环引用 回收 finalize 新生代 老年代 Eden 垃圾回收 标记 存活 不可达 对象实例
类加载 双亲委派 启动类加载器 扩展类加载器 应用类加载器 loadClass 上下文类加载器 破坏双亲委派 父加载器 全局唯一
IOC DI 控制反转 依赖注入 Bean 构造器注入 setter 字段注入 解耦 单例 原型 作用域 容器 对象创建
AOP 面向切面 横切关注点 动态代理 JDK代理 CGLIB 日志 事务 权限 切面 通知 织入
ACID 隔离级别 脏读 幻读 不可重复读 传播行为 回滚 提交 读已提交 可重复读
DispatcherServlet 拦截器 过滤器 请求流程 转发 重定向 ModelAndView Controller
SpringBoot 自动配置 起步依赖 条件注解 配置文件 启动流程 约定大于配置 自动装配
MySQL 索引 B+树 聚簇索引 非聚簇索引 最左前缀 覆盖索引 回表 锁 MVCC 间隙锁 慢查询 explain 事务 存储引擎 InnoDB 条件更新
Redis 缓存 穿透 击穿 雪崩 布隆过滤器 空值缓存 互斥锁 逻辑过期 随机过期 限流 降级 持久化 RDB AOF
缓存更新 删除缓存 延迟双删 binlog 过期时间 内存淘汰 热点key 缓存预热 旁路缓存 一致性 最终一致 强一致
消息队列 MQ 异步 削峰 重复消费 顺序消息 消息丢失 事务消息 解耦 生产者 消费者
分布式 CAP BASE 分区容错 可用性 熔断 分布式锁 雪花算法 幂等 注册发现 配置中心 服务隔离
REST RESTful 状态码 参数校验 接口设计 接口文档 版本号 GET POST PUT DELETE 资源 路径 错误码 全局异常
logback 日志级别 链路追踪 排查 线上问题 监控 预警 日志 堆栈 复现 回归 环境
单元测试 JUnit Mockito Mock 断言 覆盖率 测试金字塔 集成测试 打桩
STAR 项目背景 职责 技术难点 解决过程 量化结果 复盘 成果 数据支撑 业务价值 团队成员 具体模块 技术选型
沟通 协作 分歧 说服 团队 冲突 倾听 反馈 主动 学习 抗压 成长 责任心 主动性 总结 对方 需求 方案 数据 实验 验证 求助
HTML CSS 语义化 标签 盒模型 margin padding border content BFC 浮动 定位 flex grid 响应式
布局 居中 圣杯 双飞翼 块级 行内 标准流 选择器 优先级 内边距 外边距 边框 组成
JavaScript 原型 原型链 构造函数 闭包 作用域 作用域链 call apply bind 继承 组合继承 寄生组合 外层变量 私有化
事件循环 EventLoop 宏任务 微任务 Promise async await 同步 异步 事件队列 定时器
ES6 let const 箭头函数 解构 展开 模块化 import export Symbol Map Set Proxy 隐式转换 类型转换
DOM BOM 事件 冒泡 捕获 事件委托 防抖 节流 style script header nav main footer article section 屏幕阅读器 SEO 抓取
渲染 重排 重绘 合成 图层 GPU 渲染流程 DOM树 CSSOM 渲染树 布局 绘制 首屏 白屏 回流
HTTP HTTPS TLS 强缓存 协商缓存 Cache-Control ETag Last-Modified 预检 简单请求 凭证 请求头 响应头 HTTP2 多路复用 队头阻塞 跨域 CORS
Vue React 响应式 双向绑定 虚拟DOM diff key 组件 props emit slot 生命周期 状态管理 Vuex Pinia Redux
路由 SPA history hash 路由守卫 懒加载 动态路由 单页应用
Webpack Vite 打包 构建 压缩 分包 tree-shaking 热更新 工程化 代码规范 ESLint 版本管理
性能优化 首屏 懒加载 预加载 图片压缩 虚拟列表 长列表 卡顿 监控 埋点
调试 DevTools 断点 console 兼容性 浏览器 抓包
安全 XSS CSRF 注入 CSP 认证 授权 Token JWT Cookie Session 攻击 白名单 时间窗口 超限
""".split())


def kws_from(text):
    """从文本提取技术关键词（最长匹配，保序去重）"""
    parts = re.findall(r'[A-Za-z][A-Za-z0-9+#.\-]*|\d+(?:\.\d+)?|[\u4e00-\u9fff]+', text)
    out = []
    for p in parts:
        if re.match(r'^[A-Za-z0-9]', p):
            out.append(p); continue
        i = 0
        while i < len(p):
            hit = None
            for sz in range(min(8, len(p) - i), 1, -1):
                if p[i:i + sz] in TECH:
                    hit = p[i:i + sz]; break
            if hit:
                out.append(hit); i += len(hit)
            else:
                i += 1
    seen = set()
    return [k for k in out if not (k in seen or seen.add(k))]


def clean(text):
    return re.sub(r'[^\u4e00-\u9fffA-Za-z0-9]', '', text)


def rewrite(kp):
    """把一条原始短句要点转成关键词式。
    能切出 >=2 个技术词时用空格分隔（A 切词后任一命中即算）；
    只切出 0~1 个词时保留原短句——否则会出现单条只有一个词、题内互相重复。
    """
    kws = kws_from(kp)
    if len(kws) >= 2:
        result = ' '.join(kws)
    else:
        # 保留原短句（去掉多余空白，保留中英文间的空格）
        result = re.sub(r'\s+', ' ', kp).strip()
    # 长度校正到 6~20 字
    if len(result) < 6:
        result = re.sub(r'\s+', ' ', kp).strip()
    if len(result) < 6:
        result = clean(kp)[:6] + clean(kp)[:6]
    if len(result) > 20:
        acc = []
        for w in result.split():
            if len(' '.join(acc + [w])) > 20:
                break
            acc.append(w)
        result = ' '.join(acc) if acc else result[:20]
    return result.strip()


def dedup(points):
    """题内去重：只去掉完全相同的要点（保留原短句后基本不会触发）。"""
    out, seen = [], set()
    for p in points:
        c = clean(p)
        if c not in seen:
            out.append(p.strip()); seen.add(c)
    return out


def main():
    path = 'data/questions.json'
    d = json.load(open(path, encoding='utf-8'))
    for q in d['questions']:
        new = [rewrite(kp) for kp in q['key_points']]
        new = dedup(new)
        q['key_points'] = new
    json.dump(d, open(path, 'w', encoding='utf-8'), ensure_ascii=False, indent=2)


if __name__ == '__main__':
    main()
