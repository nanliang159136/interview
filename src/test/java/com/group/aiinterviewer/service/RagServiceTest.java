package com.group.aiinterviewer.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * RAG 检索的单元测试（<b>不启动 Spring、不读真实知识库、不调模型</b>）。
 *
 * <p>解决的问题：检索效果好坏直接决定报告里的点评"有没有依据"，
 * 而检索算法一旦改坏（比如权重填反了），表现是"报告内容变差"这种很主观的现象，很难靠肉眼发现。
 * 所以这里用 {@link TempDir} 造一个内容可控的迷你知识库，把每条规则钉成断言 ——
 * 尤其是「答'Redis 缓存穿透怎么办'时 Top1 必须是『答题要点』小节」这一条，
 * 它是任务卡写死的验收标准，单独一个测试守护。</p>
 */
class RagServiceTest {

    /** 每个测试一份独立的知识库目录。 */
    @TempDir
    Path tempDir;

    /**
     * 一份结构完整（frontmatter + 五个标准小节）的迷你知识库文档。
     *
     * <p><b>为什么长度要和真实知识库贴近</b>：检索打分里有"密度"这一项，
     * 它和片段长度呈反比。如果这里的「答题要点」只写两三行，测试会掩盖真实问题 ——
     * 我第一版就写得太短，测试绿了但拿真实知识库跑，"校招常见提问"（55 字）密度虚高，
     * 把 410 字的「答题要点」压到了第二名。所以这份样例的段落长度按真实文档的量级写，
     * 测试才真的守住验收标准。</p>
     */
    private static final String REDIS_DOC = """
            ---
            title: Redis 缓存设计
            position: java-backend
            topic: Redis
            tags: [缓存, 穿透, 雪崩]
            difficulty: 2
            source: 面经整理
            ---

            # Redis 缓存设计

            ## 核心概念
            Redis 在业务里的主流用法是旁路缓存（Cache-Aside）：读请求先查 Redis，命中就返回；
            未命中再查数据库，把结果写回 Redis 并设置过期时间。写请求是先更新数据库再删除缓存，
            避免并发下旧值覆盖新值。它本质上是拿内存换时间，代价是引入了数据不一致窗口。

            ## 校招常见提问
            - 缓存穿透、击穿、雪崩的区别和应对？
            - 怎么保证缓存和数据库的一致性？

            ## 答题要点
            - 穿透 → 空值缓存 / 布隆过滤器。特征是数据在缓存和数据库里都不存在，
              请求每次都穿过缓存打到数据库；答的时候要提到"恶意用不存在的 id 刷接口"这个场景。
            - 击穿 → 互斥锁 / 逻辑过期。特征是单个热点 key 过期的那一瞬间，
              大量并发请求同时打到数据库；空值缓存对它是无效的，因为数据是真实存在的。
            - 雪崩 → 随机过期时间 / 多级缓存 / 限流降级。特征是大批 key 同时失效，
              或 Redis 整个集群不可用，数据库瞬间被打满；核心思路是把失效时间打散并留兜底。
            - 缓存穿透、击穿、雪崩这三个词一定要先说区别再说方案：穿透看"数据存不存在"、
              击穿看"几个 key"、雪崩看"一批 key 还是整个缓存层"，顺序说反了会被认为背串了。

            ## 优秀回答范例
            我会先分清是穿透还是击穿，穿透用布隆过滤器挡掉，击穿用互斥锁重建。

            ## 常见错误回答
            - 只说加缓存而不说明失效策略
            """;

    /**
     * 第二份样例文档：HashMap 那篇。
     *
     * <p>它的存在是为了钉住"噪音不能串岗"：查 HashMap 的题时，Redis 那篇的「校招常见提问」
     * 因为也写着"区别"两个字，曾经挤进 Top3，被原样拼进评分 prompt。</p>
     */
    private static final String HASHMAP_DOC = """
            ---
            title: HashMap 与 ConcurrentHashMap
            position: java-backend
            topic: Java 集合与并发
            tags: [集合, 并发, 线程安全]
            difficulty: 2
            source: JDK 17 源码整理
            ---

            # HashMap 与 ConcurrentHashMap

            ## 核心概念
            HashMap 是数组 + 链表 + 红黑树的哈希表，默认容量 16、负载因子 0.75，
            元素数超过"容量 × 负载因子"就扩容为两倍，扩容时靠 hash 的高一位决定元素留在原位还是搬走。
            ConcurrentHashMap 在 JDK 8 之后放弃分段锁，改成 CAS 插入空桶 + synchronized 锁单个桶头节点，
            锁的粒度是一个桶，冲突少的时候几乎无锁。

            ## 校招常见提问
            - HashMap 和 ConcurrentHashMap 的区别？
            - HashMap 为什么线程不安全？

            ## 答题要点
            - 线程安全 → HashMap 完全不加锁，并发 put 可能丢数据；
              ConcurrentHashMap 用 CAS + synchronized 保证线程安全，读操作不加锁所以并发读性能更好。
            - 锁粒度 → JDK 7 是分段锁（Segment，锁一段多个桶），JDK 8 改成锁单个桶的头节点，
              粒度更细、并发度更高，也省掉了 Segment 继承 ReentrantLock 带来的内存开销。
            - 扩容机制 → HashMap 扩容两倍、单线程 rehash，扩容期间并发写会读到不一致的中间态；
              ConcurrentHashMap 支持多线程协同迁移，扩容时老桶放 ForwardingNode 让读线程帮忙搬运。
            - 使用场景 → 单线程或方法内局部变量用 HashMap；多线程共享且读多写少用 ConcurrentHashMap；
              需要对整个 map 做原子复合操作时，ConcurrentHashMap 只保证单次操作原子，复合操作仍要自己加锁。

            ## 优秀回答范例
            最核心的区别是线程安全和锁粒度，ConcurrentHashMap 在 JDK 8 里往空桶插元素用 CAS，
            桶里已有元素就锁桶头节点，所以并发度基本等于桶的数量。

            ## 常见错误回答
            - 只答"一个线程安全一个不安全"，讲不出 CAS 和 synchronized 分别用在哪
            """;

    // ==========================================================
    // 启动容错：没有知识库也要能跑
    // ==========================================================

    @Test
    @DisplayName("知识库目录不存在 → 不抛异常，检索返回空列表")
    void missingDirectoryDoesNotThrow() {
        Path missing = tempDir.resolve("not-exist");
        RagService ragService = assertDoesNotThrow(() -> new RagService(missing.toString()),
                "知识库目录不存在时构造器绝不能抛异常，否则服务起不来");

        assertNull(ragService.getBaseDir());
        assertEquals(0, ragService.size());
        assertTrue(ragService.retrieve("java-backend", "Redis 缓存穿透怎么办", 3).isEmpty());
        assertFalse(ragService.referenceExists("knowledge_base/java-backend/redis_cache.md"));
    }

    @Test
    @DisplayName("知识库目录是空的 → 检索返回空列表，服务照常")
    void emptyDirectoryReturnsNothing() {
        Path root = tempDir.resolve("knowledge_base");
        assertDoesNotThrow(() -> Files.createDirectories(root));

        RagService ragService = new RagService(root.toString());

        assertNotNull(ragService.getBaseDir());
        assertEquals(0, ragService.size());
        assertTrue(ragService.retrieve("java-backend", "Redis 缓存穿透怎么办", 3).isEmpty());
    }

    // ==========================================================
    // frontmatter 与切块
    // ==========================================================

    @Test
    @DisplayName("frontmatter 解析：title / position / tags 都对；整块缺失也能读完")
    void frontmatterIsParsedAndOptional() throws IOException {
        write("java-backend/redis_cache.md", REDIS_DOC);
        // 第二篇故意不写 frontmatter，只有正文
        write("java-backend/plain_note.md", """
                # 没有 frontmatter 的笔记

                ## 答题要点
                - 这里只有正文，也要能被读到
                """);

        RagService ragService = new RagService(tempDir.toString());
        List<RagService.Chunk> chunks = ragService.allChunks();

        RagService.Chunk redis = chunks.stream()
                .filter(chunk -> chunk.file().endsWith("redis_cache.md"))
                .findFirst()
                .orElseThrow();
        assertEquals("Redis 缓存设计", redis.docTitle(), "title 必须来自 frontmatter");
        assertEquals("java-backend", redis.position());
        assertEquals(List.of("缓存", "穿透", "雪崩"), redis.tags(), "tags 必须去掉方括号并按逗号切开");

        RagService.Chunk plain = chunks.stream()
                .filter(chunk -> chunk.file().endsWith("plain_note.md"))
                .findFirst()
                .orElseThrow();
        assertEquals("plain_note", plain.docTitle(), "缺 title 时用文件名（去 .md）兜底");
        assertEquals("java-backend", plain.position(), "缺 position 时用目录名兜底");
        assertTrue(plain.tags().isEmpty(), "没有 tags 时给空列表，不能是 null");
        assertTrue(plain.content().contains("这里只有正文"), "没有 frontmatter 也要把正文读到");
    }

    @Test
    @DisplayName("按 ## 切块：块数正确、## 之前的内容不建块、file 是 knowledge_base/{position}/{name}.md")
    void sectionsAreChunkedWithDisplayPath() throws IOException {
        write("java-backend/redis_cache.md", REDIS_DOC);

        RagService ragService = new RagService(tempDir.toString());
        List<RagService.Chunk> chunks = ragService.allChunks();

        assertEquals(5, chunks.size(), "五个 ## 小节应该切成五块");
        assertEquals(List.of("核心概念", "校招常见提问", "答题要点", "优秀回答范例", "常见错误回答"),
                chunks.stream().map(RagService.Chunk::section).collect(Collectors.toList()),
                "小节名必须按文档顺序原样取出");

        for (RagService.Chunk chunk : chunks) {
            assertEquals("knowledge_base/java-backend/redis_cache.md", chunk.file(),
                    "file 是给报告和前端看的展示路径，必须固定正斜杠且不以 ./ 开头");
            assertFalse(chunk.content().contains("# Redis 缓存设计"),
                    "## 之前的一级标题与导语必须丢弃，不能混进第一个小节");
            assertFalse(chunk.content().startsWith("## "),
                    "正文里不能带标题行本身");
        }
    }

    // ==========================================================
    // 检索效果（任务卡验收标准）
    // ==========================================================

    @Test
    @DisplayName("检索「Redis 缓存穿透怎么办」→ Top1 必须是「答题要点」，不能是「校招常见提问」")
    void topOneIsAnswerPoints() throws IOException {
        write("java-backend/redis_cache.md", REDIS_DOC);
        RagService ragService = new RagService(tempDir.toString());

        List<RagService.Chunk> retrieved = ragService.retrieve("java-backend", "Redis 缓存穿透怎么办", 3);

        assertFalse(retrieved.isEmpty(), "这条查询明明有对应文档，不该检不到");
        assertEquals("答题要点", retrieved.get(0).section(),
                "Top1 必须是判分依据「答题要点」；实际顺序="
                        + retrieved.stream().map(RagService.Chunk::section).collect(Collectors.toList()));
        assertEquals("knowledge_base/java-backend/redis_cache.md", retrieved.get(0).file());
    }

    @Test
    @DisplayName("岗位不匹配 → 检索返回空列表（不能把 java 的知识喂给前端岗）")
    void positionMustMatch() throws IOException {
        write("java-backend/redis_cache.md", REDIS_DOC);
        RagService ragService = new RagService(tempDir.toString());

        assertTrue(ragService.retrieve("web-frontend", "Redis 缓存穿透怎么办", 3).isEmpty());
        assertTrue(ragService.retrieve(null, "Redis 缓存穿透怎么办", 3).isEmpty());
        assertTrue(ragService.retrieve("java-backend", "   ", 3).isEmpty(), "空查询直接返回空，不做无意义匹配");
    }

    @Test
    @DisplayName("查 HashMap 的题 → Top3 里不得出现 Redis 那篇（噪音串岗会污染评分 prompt）")
    void hashMapQueryDoesNotLeakRedisDoc() throws IOException {
        write("java-backend/redis_cache.md", REDIS_DOC);
        write("java-backend/hashmap_concurrenthashmap.md", HASHMAP_DOC);
        RagService ragService = new RagService(tempDir.toString());

        List<RagService.Chunk> retrieved = ragService.retrieve("java-backend",
                "HashMap 和 ConcurrentHashMap 的区别", 3);

        assertFalse(retrieved.isEmpty(), "HashMap 那篇明明在知识库里，不该一条都检不到");
        List<String> files = retrieved.stream().map(RagService.Chunk::file).collect(Collectors.toList());
        assertTrue(files.stream().noneMatch(file -> file.contains("redis_cache")),
                "Redis 文档绝不能出现在 HashMap 题的检索结果里，实际=" + files);
        assertTrue(retrieved.get(0).file().contains("hashmap_concurrenthashmap"),
                "Top1 应该就是 HashMap 那篇，实际=" + retrieved.get(0).file());
    }

    @Test
    @DisplayName("前端问题查后端知识库 → 返回 0 条（不能再靠\"区别/怎么\"蹭分）")
    void unrelatedQueryReturnsNothing() throws IOException {
        write("java-backend/redis_cache.md", REDIS_DOC);
        write("java-backend/hashmap_concurrenthashmap.md", HASHMAP_DOC);
        RagService ragService = new RagService(tempDir.toString());

        assertTrue(ragService.retrieve("java-backend", "前端页面怎么做响应式布局", 3).isEmpty(),
                "整条都是噪音时必须一条都不给，而不是矮子里拔将军");
    }

    @Test
    @DisplayName("停用词剔除：只由虚词构成的查询 → 一个词都不剩，返回空列表")
    void stopWordsOnlyQueryReturnsNothing() throws IOException {
        write("java-backend/redis_cache.md", REDIS_DOC);
        RagService ragService = new RagService(tempDir.toString());

        assertTrue(ragService.retrieve("java-backend", "怎么 可以 一下 区别", 3).isEmpty());
        assertTrue(RagService.tokenizeQuery("怎么 可以 一下 区别").isEmpty(), "切完只剩停用词就该是空列表");
    }

    // ==========================================================
    // 「答题要点」保底入选
    // ==========================================================

    /** 用来拉长「答题要点」正文的填充文字（不含任何查询词，只为压低密度）。 */
    private static final String PADDING =
            "这是用来拉长片段的填充文字，避免密度虚高。这是用来拉长片段的填充文字，避免密度虚高。"
                    + "这是用来拉长片段的填充文字，避免密度虚高。这是用来拉长片段的填充文字，避免密度虚高。"
                    + "这是用来拉长片段的填充文字，避免密度虚高。这是用来拉长片段的填充文字，避免密度虚高。";

    @Test
    @DisplayName("保底规则：文档有其它小节进 top3 时，它的「答题要点」必须一并入选，且条数不变")
    void answerKeyPointsAlwaysIncludedWhenDocMatched() throws IOException {
        // A 篇的「核心概念」命中全部 5 个词（分数最高），「答题要点」只命中 2 个词且加了填充（分数垫底）
        write("java-backend/a_topic.md", document("A 文档",
                "alpha beta gamma delta epsilon", "alpha beta " + PADDING));
        write("java-backend/b_topic.md", document("B 文档",
                "alpha beta gamma delta epsilon", "epsilon"));
        write("java-backend/c_topic.md", document("C 文档",
                "alpha beta gamma delta epsilon", "epsilon"));

        RagService ragService = new RagService(tempDir.toString());
        List<RagService.Chunk> retrieved = ragService.retrieve("java-backend",
                "alpha beta gamma delta epsilon", 3);
        List<String> labels = retrieveLabels(retrieved);

        assertEquals(3, retrieved.size(), "保底是**替换**不是追加，条数必须还是 3，实际=" + labels);
        assertTrue(labels.contains("a_topic.md#答题要点"),
                "判分标尺不能被挤出 top3，A 篇的「答题要点」必须入选，实际=" + labels);
        assertFalse(labels.contains("a_topic.md#核心概念"),
                "被替换掉的应该是 A 篇分数最低的那条，实际=" + labels);
    }

    @Test
    @DisplayName("保底规则不能硬塞：那篇文档的「答题要点」自己没命中够 2 个词就不塞")
    void answerKeyPointsNotForcedWhenNoHit() throws IOException {
        // D 篇「答题要点」只命中 1 个词（alpha），不够 MIN_HITS → 不允许被强行塞进来
        write("java-backend/b_topic.md", document("B 文档",
                "alpha beta gamma delta epsilon", "epsilon"));
        write("java-backend/c_topic.md", document("C 文档",
                "alpha beta gamma delta epsilon", "epsilon"));
        write("java-backend/d_topic.md", document("D 文档",
                "alpha beta gamma delta epsilon", "alpha"));

        RagService ragService = new RagService(tempDir.toString());
        List<RagService.Chunk> retrieved = ragService.retrieve("java-backend",
                "alpha beta gamma delta epsilon", 3);
        List<String> labels = retrieveLabels(retrieved);

        assertEquals(3, retrieved.size(), "实际=" + labels);
        assertFalse(labels.contains("d_topic.md#答题要点"),
                "没命中的答题要点硬塞进来就是新噪音，实际=" + labels);
    }

    // ==========================================================
    // 引用校验与拼 prompt
    // ==========================================================

    @Test
    @DisplayName("referenceExists：存在的文件 true / 不存在 false / 带 .. 的路径一律 false")
    void referenceExistsChecksRealFiles() throws IOException {
        write("java-backend/redis_cache.md", REDIS_DOC);
        RagService ragService = new RagService(tempDir.toString());

        assertTrue(ragService.referenceExists("knowledge_base/java-backend/redis_cache.md"));
        assertFalse(ragService.referenceExists("knowledge_base/java-backend/nope.md"), "编造的文件名必须判不存在");
        assertFalse(ragService.referenceExists("knowledge_base/../etc/passwd"), "路径穿越必须拒绝");
        assertFalse(ragService.referenceExists("data/questions.json"), "不在 knowledge_base/ 下的引用必须拒绝");
        assertFalse(ragService.referenceExists(""), "空字符串必须判不存在");
        assertFalse(ragService.referenceExists(null), "null 必须判不存在");
    }

    @Test
    @DisplayName("buildPromptBlock：空列表给兜底文案；有片段时带文件/标题/小节三要素")
    void promptBlockFormatsChunks() throws IOException {
        write("java-backend/redis_cache.md", REDIS_DOC);
        RagService ragService = new RagService(tempDir.toString());

        assertEquals("（本次没有可用的知识库片段，references 请返回空数组）",
                ragService.buildPromptBlock(List.of()), "空检索结果必须给模型一句明确说明，否则它会自己编引用");

        String block = ragService.buildPromptBlock(ragService.retrieve("java-backend", "Redis 缓存穿透怎么办", 3));
        assertTrue(block.contains("【片段1】"), "片段要从 1 开始编号");
        assertTrue(block.contains("文件：knowledge_base/java-backend/redis_cache.md"), "必须给出可照抄的 file");
        assertTrue(block.contains("标题：Redis 缓存设计"));
        assertTrue(block.contains("小节：答题要点"));
        assertTrue(block.contains("references"), "末尾要有'只能从这里挑'的约束句");
    }

    // ==========================================================
    // 测试辅助
    // ==========================================================

    /**
     * 在临时知识库里写一个文件。
     *
     * @param relativePath 相对知识库根的路径
     * @param content      文件内容
     */
    private void write(String relativePath, String content) throws IOException {
        Path file = tempDir.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    /**
     * 造一篇只有「核心概念」和「答题要点」两节的迷你文档（保底规则用得上，也够测分数关系）。
     *
     * @param title       文档标题
     * @param coreContent 「核心概念」正文
     * @param keyPoints   「答题要点」正文
     * @return markdown 全文
     */
    private static String document(String title, String coreContent, String keyPoints) {
        return "---\n"
                + "title: " + title + "\n"
                + "position: java-backend\n"
                + "tags: []\n"
                + "---\n\n"
                + "# " + title + "\n\n"
                + "## 核心概念\n" + coreContent + "\n\n"
                + "## 答题要点\n" + keyPoints + "\n";
    }

    /**
     * 把检索结果压成"文件名#小节名"，方便断言（完整路径太长，断言里看不清）。
     *
     * @param retrieved 检索结果
     * @return 标签列表
     */
    private static List<String> retrieveLabels(List<RagService.Chunk> retrieved) {
        return retrieved.stream()
                .map(chunk -> chunk.file().substring(chunk.file().lastIndexOf('/') + 1)
                        + "#" + chunk.section())
                .collect(Collectors.toList());
    }
}
