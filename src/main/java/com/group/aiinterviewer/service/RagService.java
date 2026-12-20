package com.group.aiinterviewer.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * RAG 检索服务：把知识库里的 markdown 切成片段，按"和这道题相关不相关"排序，取前几段喂给报告模型。
 *
 * <p><b>解决的问题</b>：报告模型只会"凭感觉"点评。如果不给它任何参考资料，
 * 它给的"你这题应该补 X"可能和岗位真实考点无关，甚至会编出知识库里没有的文档名。
 * RAG 的作用就是：先把知识库里<b>真的写了的东西</b>找出来几段塞进 prompt，
 * 模型点评时只能基于这些片段说事，报告里的 {@code references} 也只能从这里挑。</p>
 *
 * <p><b>为什么不用向量库/分词库</b>：本项目禁止引入新依赖，知识库规模也就几十篇文档。
 * 用一个"中文 2 字滑窗 + ASCII 整段"的简易切词 + 词覆盖率打分，效果已经够用，
 * 而且答辩时能用一句话讲清算法（见 {@link #retrieve}）。</p>
 *
 * <p><b>启动容错</b>（和 {@link QuestionBankService} 保持同一套风格）：
 * 知识库目录不存在、文件读不了、frontmatter 写错，都<b>只打日志、绝不让服务启动失败</b> ——
 * 因为知识库是 B 同学的产出，他还没交的时候我们也要能开发和演示。</p>
 */
@Service
public class RagService {

    private static final Logger log = LoggerFactory.getLogger(RagService.class);

    /** 配置缺省值：知识库放在仓库根目录的 knowledge_base/ 下。 */
    private static final String DEFAULT_DIR = "./knowledge_base";

    /** 展示路径前缀。报告里的 {@code file} 字段<b>永远</b>以它开头（契约示例就是这样）。 */
    private static final String DISPLAY_PREFIX = "knowledge_base/";

    /** frontmatter 里我们只关心这三个键，其余（topic/difficulty/source）读了也没用，直接忽略。 */
    private static final String KEY_TITLE = "title";
    private static final String KEY_POSITION = "position";
    private static final String KEY_TAGS = "tags";

    /** 二级标题前缀：知识库约定用 {@code ## 小节名} 切块。 */
    private static final String SECTION_PREFIX = "## ";

    /** 单块正文塞进 prompt 时的最大字数（太长会把 prompt 撑爆、还会盖住别的片段）。 */
    private static final int MAX_CHUNK_CHARS = 400;

    /** 整个"知识库片段"段落的最大字数，超了按顺序丢掉后面的块。 */
    private static final int MAX_BLOCK_CHARS = 1500;

    /** 检索不到片段时给模型的固定说明（报告里的 references 就应该是空数组）。 */
    private static final String EMPTY_BLOCK = "（本次没有可用的知识库片段，references 请返回空数组）";

    /** 拼在片段段落末尾的约束句：防止模型自己发明文件名。 */
    private static final String BLOCK_FOOTER = "以上片段仅供判分参考，`references` 只能从这里挑，`file` 必须原样照抄。";

    /** 各小节的权重：见 {@link #sectionWeight} 里的理由。 */
    private static final Map<String, Double> SECTION_WEIGHTS = Map.of(
            "答题要点", 1.4,
            "常见错误回答", 1.2,
            "核心概念", 1.0,
            "优秀回答范例", 0.9,
            "校招常见提问", 0.6);

    /**
     * 停用词表：2 字滑窗会把虚词/疑问词/元词当成关键词，必须剔掉。
     *
     * <p><b>要解决的噪音</b>：{@code "HashMap 和 ConcurrentHashMap 的区别"} 里滑出"区别"，
     * 而《Redis 缓存设计》的「校招常见提问」写着"缓存穿透、击穿、雪崩的<b>区别</b>和应对"，
     * 于是 Redis 文档硬是挤进了 HashMap 那道题的 Top3，被原样拼进评分 prompt。
     * 模型照着 Redis 去判 HashMap，甚至把《Redis 缓存设计》写进 references —— 报告直接失真。</p>
     *
     * <p><b>边界</b>："实现/使用/通过/进行/数据/缓存"这些是<b>真实技术词</b>，绝不能进表，
     * 否则"缓存穿透"这类查询会被自己削掉一半关键词。</p>
     */
    private static final Set<String> STOP_GRAMS = Set.of(
            "怎么", "什么", "如何", "为什", "么办", "可以", "一般", "这个", "那个", "时候",
            "是否", "哪些", "需要", "以及", "所以", "因为", "但是", "如果", "问题", "区别",
            "介绍", "说说", "讲讲", "一下", "我们", "你们", "他们", "就是", "还是", "或者",
            "然后", "这么", "那么", "知道", "觉得", "认为", "大概", "主要", "应该", "可能",
            "一些", "比较", "之类", "等等", "关于", "对于",
            // 这 4 个是"什么是/怎么样/怎么做/怎么用"滑出来的尾巴，实测会漏（"什么是缓存击穿" → 什么 + 么是）
            "么是", "么样", "么做", "么用",
            "the", "and", "is", "are", "of", "what", "how", "does", "do", "in", "on", "to",
            "for", "a", "an");

    /** 命中门槛：至少命中 2 个词才算候选（单个词的巧合命中太弱，宁可少给）。 */
    private static final int MIN_HITS = 2;

    /** 「答题要点」小节名：它是评分 prompt 里的"标尺"，所以享受保底入选（见 ensureAnswerKeyPoints）。 */
    private static final String KEY_SECTION = "答题要点";

    /** 统一排序：分数降序 → 文件名 → 小节名（同分也稳定，报告才能逐字节复现）。 */
    private static final Comparator<ScoredChunk> RANKING = Comparator
            .comparingDouble(ScoredChunk::score)
            .reversed()
            .thenComparing(item -> item.chunk().file())
            .thenComparing(item -> item.chunk().section());

    /** 标题/标签命中的加成倍数：见 {@link #score}。 */
    private static final double TITLE_TAG_BONUS = 1.5;

    /** 相对阈值：低于首条分数 30% 的尾巴一律丢弃（兜底，防止"矮子里拔将军"）。 */
    private static final double RELATIVE_THRESHOLD = 0.3;

    /** 知识库根目录；{@code null} 表示没找到（此时检索恒为空、引用一律判为不存在）。 */
    private final Path baseDir;

    /** 全部片段，启动时一次读完（知识库很小，没必要每次检索都读盘）。 */
    private final List<Chunk> chunks;

    /**
     * 构造即加载。
     *
     * <p><b>关于"包级可见的重载"</b>：Java 不允许两个同签名（都是单个 {@code String}）的构造器共存，
     * 而单测要直接 {@code new RagService(tempDir)} 造临时知识库。所以这里只保留一个构造器 ——
     * 它的参数在 Spring 里由 {@code @Value} 注入，在单测里直接传字符串，两边都能用，
     * 不需要再写一个只是为了改可见性的重载。</p>
     *
     * @param knowledgeBaseDir 知识库目录，来自 app.knowledge-base-dir，默认 ./knowledge_base
     */
    public RagService(@Value("${app.knowledge-base-dir:./knowledge_base}") String knowledgeBaseDir) {
        Path located = locateBaseDir(knowledgeBaseDir);
        // 统一转成绝对路径：否则一旦工作目录变化，referenceExists 拼出来的路径就可能指错地方
        this.baseDir = located == null ? null : located.toAbsolutePath().normalize();
        if (this.baseDir == null) {
            // 任务卡硬要求：知识库为空不能报错，服务照常启动，只是检索返回空
            log.warn("知识库目录不存在，RAG 检索将返回空结果：{}", knowledgeBaseDir);
            this.chunks = List.of();
            return;
        }
        this.chunks = List.copyOf(loadChunks(this.baseDir));
        log.info("知识库加载成功：{} 篇文档 / {} 个片段，位置：{}",
                countDocuments(this.chunks), this.chunks.size(), this.baseDir);
    }

    // ==========================================================
    // 对外能力：检索 / 拼 prompt / 校验引用
    // ==========================================================

    /**
     * 检索与某道题最相关的知识库片段。
     *
     * <p><b>算法（答辩一句话版）</b>：先剔掉"怎么/区别/可以"这类虚词，再统计每个片段命中多少词；
     * 用"覆盖率"衡量"查询被覆盖了多少"，用"密度"惩罚长段落刷分，乘上按小节类型给的权重，
     * 命中标题/标签的再乘 1.5 倍加成；最后丢掉命中不足 2 个词的、丢掉远低于首条的尾巴。</p>
     *
     * @param positionId 岗位 id（java-backend / web-frontend / qa-test / data-dev），只在该岗位的片段里检索
     * @param query      检索词（题干 + 学生答案拼出来的长文本）
     * @param topK       最多返回几个片段
     * @return 按相关度降序的片段；查不到返回空列表（不返回 null）
     */
    public List<Chunk> retrieve(String positionId, String query, int topK) {
        if (positionId == null || positionId.isBlank() || query == null || query.isBlank() || topK <= 0) {
            return List.of();
        }
        List<String> tokens = tokenizeQuery(query);
        if (tokens.isEmpty()) {
            // 切完词只剩停用词 → 说明这句查询没有任何可检索的实词，直接不给片段
            return List.of();
        }

        List<ScoredChunk> scored = new ArrayList<>();
        for (Chunk chunk : chunks) {
            if (!positionId.equals(chunk.position())) {
                continue;
            }
            ScoredChunk scoredChunk = score(chunk, tokens);
            // 命中不足 2 个词 = 只有一个词撞上了，跟这道题基本无关，塞进 prompt 只会干扰模型
            if (scoredChunk.hits() >= MIN_HITS) {
                scored.add(scoredChunk);
            }
        }
        if (scored.isEmpty()) {
            return List.of();
        }

        // 同分时按 file 再按 section 排，保证每次跑出来的顺序都一样（报告才可复现、可逐字节比对）
        scored.sort(RANKING);

        // 相对阈值：比首条低太多的片段属于"矮子里拔将军"，宁可不给
        double floor = scored.get(0).score() * RELATIVE_THRESHOLD;

        List<ScoredChunk> picked = new ArrayList<>();
        for (ScoredChunk item : scored) {
            if (picked.size() >= topK || item.score() < floor) {
                break;
            }
            picked.add(item);
        }

        // 保底：命中的文档必须把自己的「答题要点」带上（理由见 ensureAnswerKeyPoints）
        ensureAnswerKeyPoints(picked, scored, topK);
        picked.sort(RANKING);

        List<Chunk> result = new ArrayList<>(picked.size());
        for (ScoredChunk item : picked) {
            result.add(item.chunk());
            log.debug("检索命中 {} / 「{}」 hits={} score={}", item.chunk().file(),
                    item.chunk().section(), item.hits(), item.score());
        }
        return result;
    }

    /**
     * 「答题要点」保底入选：凡有任意小节进 top_k 的文档，这篇文档的「答题要点」也必须在结果里。
     *
     * <p><b>为什么需要这条规则（这不是排名作弊）</b>：评分 prompt 里两类片段地位不同 ——
     * 「优秀回答范例」「常见错误回答」是给学生看的<b>参考内容</b>，而「答题要点」是模型打分的<b>标尺</b>。
     * 标尺不能因为某段参考文字"更像素生的答案"就被挤出 top_k。实测 5 个查询里「答题要点」
     * 只有 1 次拿到 Top1，现在知识库只有 10 个片段时 top_k=3 还能挤进去，等 B 交 25~50 个片段，
     * 它排到第 4 就直接掉出 prompt 了 —— 那是真实功能损失，不是排名好看不好看的问题。</p>
     *
     * <p><b>为什么不用抬权重解决</b>：把「答题要点」权重抬到 2.2 也能让 5 个查询都对，
     * 但 2.2 是个说不清来历的魔数，评委一问"为什么是 2.2"就答不上来；
     * 而"标尺必须入选"是一句话能讲清的业务规则。</p>
     *
     * <p><b>口径</b>：只在被替换的文档内部动手 —— 用该文档「答题要点」替换掉该文档
     * 分数最低的非「答题要点」条目，结果条数不增加；且该「答题要点」必须自己也过了
     * {@link #MIN_HITS} 门槛，否则宁可不塞（避免硬塞进来的答题要点变成新噪音）。</p>
     *
     * @param picked   已按分数降序切好的 top_k（原地修改）
     * @param sorted   全部候选的全序列表（用来捞没进 top_k 的「答题要点」）
     * @param topK     结果上限
     */
    private static void ensureAnswerKeyPoints(List<ScoredChunk> picked, List<ScoredChunk> sorted, int topK) {
        if (picked.isEmpty()) {
            return;
        }
        // 先收集"进榜的文档"，避免边遍历边改列表
        Set<String> matchedFiles = new LinkedHashSet<>();
        for (ScoredChunk item : picked) {
            matchedFiles.add(item.chunk().file());
        }

        for (String file : matchedFiles) {
            boolean alreadyHasKeyPoints = false;
            for (ScoredChunk item : picked) {
                if (item.chunk().file().equals(file) && KEY_SECTION.equals(item.chunk().section())) {
                    alreadyHasKeyPoints = true;
                    break;
                }
            }
            if (alreadyHasKeyPoints) {
                continue;
            }

            // 去全序表里找这篇文档的「答题要点」，且要求它自己也够命中门槛
            ScoredChunk keyPointsChunk = null;
            for (ScoredChunk item : sorted) {
                if (item.chunk().file().equals(file)
                        && KEY_SECTION.equals(item.chunk().section())
                        && item.hits() >= MIN_HITS) {
                    keyPointsChunk = item;
                    break;
                }
            }
            if (keyPointsChunk == null) {
                continue;
            }

            // 找这篇文档在榜内分数最低的"非答题要点"条目当替补位
            int victimIndex = -1;
            double lowestScore = Double.MAX_VALUE;
            for (int index = 0; index < picked.size(); index++) {
                ScoredChunk item = picked.get(index);
                if (!item.chunk().file().equals(file) || KEY_SECTION.equals(item.chunk().section())) {
                    continue;
                }
                if (item.score() < lowestScore) {
                    lowestScore = item.score();
                    victimIndex = index;
                }
            }

            if (victimIndex < 0) {
                // 这篇文档在榜里只有「答题要点」一条 —— 不可能走到这里（上面已跳过），防御性处理
                continue;
            }
            ScoredChunk replaced = picked.set(victimIndex, keyPointsChunk);
            log.debug("答题要点保底入选：{}，替换掉 {}", keyPointsChunk.chunk().file() + "#" + KEY_SECTION,
                    replaced.chunk().file() + "#" + replaced.chunk().section());
        }
    }

    /**
     * 把检索结果拼成提示词里的"知识库片段"段落。
     *
     * @param retrieved 检索结果（可为空列表）
     * @return 可直接替换 {@code {{references}}} 的文本
     */
    public String buildPromptBlock(List<Chunk> retrieved) {
        if (retrieved == null || retrieved.isEmpty()) {
            // 没有片段时也必须有话说，否则模型会自己编引用
            return EMPTY_BLOCK;
        }
        StringBuilder block = new StringBuilder();
        int index = 1;
        for (Chunk chunk : retrieved) {
            String piece = "【片段" + index + "】文件：" + chunk.file()
                    + " ｜ 标题：" + chunk.docTitle()
                    + " ｜ 小节：" + chunk.section() + "\n"
                    + abbreviateContent(chunk.content()) + "\n\n";
            // 总长封顶：超了就按顺序丢掉后面的块（前面的分更高，更该留下）
            if (block.length() + piece.length() > MAX_BLOCK_CHARS) {
                log.debug("知识库片段已达 {} 字上限，丢弃后续片段（从第 {} 块开始）", MAX_BLOCK_CHARS, index);
                break;
            }
            block.append(piece);
            index++;
        }
        block.append(BLOCK_FOOTER);
        return block.toString().trim();
    }

    /**
     * 判断报告里的某条引用指向的文件是否真实存在。
     *
     * <p>为什么不能直接用 {@code Path.of(file)} 判存在：那个路径是相对<b>当前工作目录</b>的，
     * 而工作目录可能是仓库根、也可能是别的子目录，一换目录判断就失真。
     * 所以统一按"去掉展示前缀 → 拼到知识库根目录上"来判，位置永远是同一个。</p>
     *
     * @param file 展示路径，形如 knowledge_base/java-backend/redis_cache.md
     * @return true 表示知识库里确实有这篇文档
     */
    public boolean referenceExists(String file) {
        if (file == null || file.isBlank()) {
            return false;
        }
        // 反斜杠一律当正斜杠，避免 Windows 上传进来的路径判不过
        String displayPath = file.trim().replace('\\', '/');
        if (displayPath.contains("..")) {
            log.warn("引用路径包含 ..，按路径穿越拒绝：{}", displayPath);
            return false;
        }
        if (!displayPath.startsWith(DISPLAY_PREFIX)) {
            log.warn("引用不在知识库目录内，已拒绝：{}", displayPath);
            return false;
        }
        if (baseDir == null) {
            // 知识库没加载成功时一律判"不存在"，报告里的 references 才会是 []
            return false;
        }
        Path target = baseDir.resolve(displayPath.substring(DISPLAY_PREFIX.length())).normalize();
        // baseDir 已是绝对路径，所以这一次前缀判断就够（上面已拒掉 ..，这里是第二道保险）
        if (!target.startsWith(baseDir)) {
            log.warn("引用解析后逃出了知识库目录，已拒绝：{}", displayPath);
            return false;
        }
        return Files.isRegularFile(target);
    }

    /**
     * @return 已加载的片段数（启动日志和冒烟测试用）
     */
    public int size() {
        return chunks.size();
    }

    /**
     * 全部片段（只给同包的单元测试用，用来断言 frontmatter 与切块结果）。
     *
     * <p>故意不加 {@code public}：它不是业务能力，只是为了让测试能看清"到底切成了什么"。</p>
     *
     * @return 不可变片段列表
     */
    List<Chunk> allChunks() {
        return chunks;
    }

    /**
     * @return 知识库根目录的<b>绝对路径</b>（工作目录怎么变都不会漂）；没找到时为 null
     */
    public Path getBaseDir() {
        return baseDir;
    }

    // ==========================================================
    // 加载与解析
    // ==========================================================

    /**
     * 找知识库目录：先当前目录，再上一级目录（工作目录可能是仓库根，也可能是某个子目录）。
     *
     * @param configured 配置值
     * @return 目录路径；两处都没有返回 null
     */
    private static Path locateBaseDir(String configured) {
        String normalized = (configured == null || configured.isBlank()) ? DEFAULT_DIR : configured.trim();
        Path current = Path.of(normalized);
        if (Files.isDirectory(current)) {
            return current;
        }
        Path parent = Path.of("..").resolve(normalized).normalize();
        if (Files.isDirectory(parent)) {
            return parent;
        }
        return null;
    }

    /**
     * 读全部文档并切块：knowledge_base/{position}/*.md。
     *
     * @param root 知识库根目录
     * @return 片段列表
     */
    private List<Chunk> loadChunks(Path root) {
        List<Path> positionDirs;
        try (Stream<Path> stream = Files.list(root)) {
            positionDirs = stream.filter(Files::isDirectory)
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        } catch (IOException listException) {
            log.warn("读取知识库目录失败 {}：{}", root, listException.toString());
            return List.of();
        }

        List<Chunk> loaded = new ArrayList<>();
        for (Path positionDir : positionDirs) {
            String dirName = positionDir.getFileName().toString();
            List<Path> markdownFiles;
            try (Stream<Path> stream = Files.list(positionDir)) {
                markdownFiles = stream.filter(Files::isRegularFile)
                        .filter(item -> item.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".md"))
                        .sorted(Comparator.comparing(Path::toString))
                        .toList();
            } catch (IOException listException) {
                // 单个岗位目录读不了，不影响其它岗位
                log.warn("读取知识库岗位目录失败 {}：{}，已跳过", positionDir, listException.toString());
                continue;
            }
            for (Path markdown : markdownFiles) {
                loaded.addAll(parseDocument(markdown, dirName));
            }
        }
        return loaded;
    }

    /**
     * 解析一篇 markdown：frontmatter → 按 {@code ## } 切块。
     *
     * @param file    文件路径
     * @param dirName 所在目录名（= 岗位 id，frontmatter 写错时靠它兜底）
     * @return 该文档的片段列表（读不了返回空列表）
     */
    private List<Chunk> parseDocument(Path file, String dirName) {
        String raw;
        try {
            raw = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException readException) {
            log.warn("读取知识库文件失败 {}：{}，已跳过", file, readException.toString());
            return List.of();
        }

        FrontMatter frontMatter = splitFrontMatter(raw);
        if (frontMatter.fields().isEmpty()) {
            // frontmatter 缺失/写坏不跳过文件：当普通 markdown 读，标题和岗位都走兜底
            log.warn("知识库文件没有可用的 frontmatter，按普通 markdown 处理：{}", file);
        }

        String fileName = file.getFileName().toString();
        String title = frontMatter.fields().getOrDefault(KEY_TITLE, "");
        if (title.isBlank()) {
            title = fileName.replaceAll("(?i)\\.md$", "");   // 缺 title → 用文件名兜底
        }
        String declaredPosition = frontMatter.fields().getOrDefault(KEY_POSITION, "");
        if (!declaredPosition.isBlank() && !declaredPosition.equals(dirName)) {
            // 归属以物理目录为准：否则拼出来的 file 路径和真实位置对不上，referenceExists 会判不存在
            log.warn("frontmatter position({}) 与目录名({}) 不一致，以目录名为准：{}", declaredPosition, dirName, file);
        }
        List<String> tags = parseTags(frontMatter.fields().get(KEY_TAGS));
        String displayFile = DISPLAY_PREFIX + dirName + "/" + fileName;

        return chunkBySection(frontMatter.body(), title.trim(), dirName, displayFile, tags);
    }

    /**
     * 按行首 {@code ## } 切二级小节。
     *
     * <p>第一个 {@code ##} 之前的内容（通常是 {@code # 一级标题} 和导语）<b>丢弃不建块</b> ——
     * 那部分是文档标题和背景介绍，不含判分要点，塞进 prompt 只会白占字数。</p>
     *
     * @param body        frontmatter 之后的正文
     * @param docTitle    文档标题
     * @param position    岗位 id
     * @param displayFile 展示路径
     * @param tags        标签
     * @return 片段列表
     */
    private static List<Chunk> chunkBySection(String body, String docTitle, String position,
                                              String displayFile, List<String> tags) {
        List<Chunk> result = new ArrayList<>();
        String currentSection = null;
        StringBuilder buffer = new StringBuilder();
        for (String line : body.split("\n", -1)) {
            if (line.startsWith(SECTION_PREFIX)) {
                addChunk(result, docTitle, position, currentSection, displayFile, buffer.toString(), tags);
                currentSection = line.substring(SECTION_PREFIX.length()).trim();
                buffer.setLength(0);
                continue;
            }
            if (currentSection != null) {
                buffer.append(line).append('\n');
            }
        }
        addChunk(result, docTitle, position, currentSection, displayFile, buffer.toString(), tags);
        return result;
    }

    /**
     * 落一个片段（正文为空的就不建了，空小节对判分没有任何信息量）。
     *
     * @param result         结果列表
     * @param docTitle       文档标题
     * @param position       岗位 id
     * @param section        小节名
     * @param displayFile    展示路径
     * @param rawContent     原始正文
     * @param tags           标签
     */
    private static void addChunk(List<Chunk> result, String docTitle, String position, String section,
                                 String displayFile, String rawContent, List<String> tags) {
        if (section == null) {
            return;
        }
        String content = rawContent.trim();
        if (content.isEmpty()) {
            return;
        }
        result.add(new Chunk(docTitle, position, section, displayFile, content, tags));
    }

    /**
     * 拆 frontmatter：只认文件开头 {@code ---} 到下一个 {@code ---} 之间的 {@code key: value}。
     *
     * <p>为什么手写不用 yaml 库：项目禁止新依赖，而我们只需要读三个标量字段，
     * 手写 30 行比引一个库更可控，写错也只会退化成"没有 frontmatter"，不会抛异常。</p>
     *
     * @param raw 文件全文
     * @return frontmatter 字段 + 正文
     */
    private static FrontMatter splitFrontMatter(String raw) {
        String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);

        int start = 0;
        while (start < lines.length && lines[start].trim().isEmpty()) {
            start++;
        }
        if (start >= lines.length || !"---".equals(lines[start].trim())) {
            return new FrontMatter(Map.of(), normalized);
        }

        Map<String, String> fields = new LinkedHashMap<>();
        int cursor = start + 1;
        boolean closed = false;
        while (cursor < lines.length) {
            String line = lines[cursor];
            if ("---".equals(line.trim())) {
                closed = true;
                cursor++;
                break;
            }
            int colon = line.indexOf(':');
            if (colon > 0) {
                String key = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String value = line.substring(colon + 1).trim();
                if (KEY_TITLE.equals(key) || KEY_POSITION.equals(key) || KEY_TAGS.equals(key)) {
                    fields.put(key, value);
                }
            }
            cursor++;
        }
        if (!closed) {
            // 只有开头没有结尾：当成没有 frontmatter，整篇当正文，绝不能把正文吃掉
            log.warn("知识库文件的 frontmatter 没有闭合的 ---，整篇按正文处理");
            return new FrontMatter(Map.of(), normalized);
        }

        StringBuilder body = new StringBuilder();
        for (int index = cursor; index < lines.length; index++) {
            body.append(lines[index]).append('\n');
        }
        return new FrontMatter(fields, body.toString());
    }

    /**
     * 解析 {@code tags: [缓存, 穿透, 雪崩]}。
     *
     * @param value frontmatter 里的原始值
     * @return 标签列表；解析失败返回空列表（绝不抛异常）
     */
    private static List<String> parseTags(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        String text = value.trim();
        if (text.startsWith("[")) {
            text = text.substring(1);
        }
        if (text.endsWith("]")) {
            text = text.substring(0, text.length() - 1);
        }
        List<String> tags = new ArrayList<>();
        for (String part : text.split("[,，、]")) {
            String tag = part.trim().replace("\"", "").replace("'", "");
            if (!tag.isEmpty()) {
                tags.add(tag);
            }
        }
        return tags.isEmpty() ? List.of() : List.copyOf(tags);
    }

    // ==========================================================
    // 打分
    // ==========================================================

    /**
     * 给一个片段打相关性分。
     *
     * <p><b>比较时把正文整体转小写</b>：查询里的 ASCII 词在切词阶段已被小写化（Redis → redis），
     * 如果正文按原样比较，"HashMap" 永远匹配不到 "hashmap"，HashMap 那道题就检索不到 HashMap 文档。
     * 所以两边必须统一小写再比。</p>
     *
     * <p><b>标题/标签加成</b>：文档标题和 tags 是作者亲手标的主题，命中它比命中正文更可信 ——
     * 这也正好解决"HashMap 的题应该优先拿到 HashMap 那篇"。加成只给"既命中正文、又出现在标题/标签里"
     * 的词，避免把只在标题里出现的词算成命中。</p>
     *
     * @param chunk  片段
     * @param tokens 查询词（已去重、已剔停用词）
     * @return 带命中数与分数的片段
     */
    private static ScoredChunk score(Chunk chunk, List<String> tokens) {
        String content = chunk.content().toLowerCase(Locale.ROOT);
        String subject = (chunk.docTitle() + " " + String.join(" ", chunk.tags())).toLowerCase(Locale.ROOT);

        int hits = 0;
        boolean subjectHits = false;
        for (String token : tokens) {
            if (!content.contains(token)) {
                continue;
            }
            hits++;
            if (subject.contains(token)) {
                subjectHits = true;
            }
        }
        if (hits == 0) {
            return new ScoredChunk(chunk, 0, 0.0);
        }
        // 覆盖率：查询里有多少词被这段内容覆盖了（0~1）
        double coverage = hits / (double) tokens.size();
        // 密度：命中词数除以"每 100 字算 1 份"，防止"段落长所以命中多"刷分。
        // 分母有 100 字下限：不足 100 字的小节按 100 字算 —— 否则 55 字的「校招常见提问」
        // 这种"索引型"短小节密度会虚高到压过 400 字的「答题要点」（实测 0.7045 > 0.6671，Top1 就错了）。
        // 这不是调权重，是补一个"极短文本不算信息密度高"的漏洞。
        double density = hits / (Math.max(content.length(), 100) / 100.0 + 1.0);
        double score = (coverage * 0.7 + density * 0.3) * sectionWeight(chunk.section());
        if (subjectHits) {
            score *= TITLE_TAG_BONUS;
        }
        return new ScoredChunk(chunk, hits, score);
    }

    /**
     * 小节权重。
     *
     * <p><b>为什么必须有这个权重</b>：{@code 校招常见提问} 那段里也写着"缓存穿透、击穿、雪崩"，
     * 纯按字面匹配它会压过 {@code 答题要点}，而报告是要拿"答题要点"当判分依据的。
     * 一句话解释权重：<b>答题要点是判分依据，常见提问只是索引</b> ——
     * 所以前者 1.4、后者 0.6；{@code 常见错误回答} 1.2 是因为"学生踩了这个坑"这件事对点评很有用。</p>
     *
     * @param section 小节名
     * @return 权重
     */
    private static double sectionWeight(String section) {
        if (section == null) {
            return 1.0;
        }
        return SECTION_WEIGHTS.getOrDefault(section.trim(), 1.0);
    }

    /**
     * 切查询词：中文连续段做 2 字滑窗，ASCII 连续段整段小写当一个词，最后剔掉停用词。
     *
     * <p>中文 2 字滑窗的例子："缓存穿透" → 缓存 / 存穿 / 穿透。
     * 这样不需要分词库也能匹配上"缓存穿透""缓存击穿"里的"缓存"。</p>
     *
     * <p>滑窗的副作用是把虚词也切出来了（"怎么办" → 怎么 / 么办），这些词几乎每篇文档都有，
     * 会让无关片段白蹭分数，所以在最后统一按 {@link #STOP_GRAMS} 剔除。</p>
     *
     * @param query 查询文本
     * @return 去重且去掉停用词后的词（保持出现顺序）
     */
    static List<String> tokenizeQuery(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        String text = query.trim();
        LinkedHashSet<String> tokens = new LinkedHashSet<>();
        int index = 0;
        while (index < text.length()) {
            char current = text.charAt(index);
            if (isChinese(current)) {
                int end = index;
                while (end < text.length() && isChinese(text.charAt(end))) {
                    end++;
                }
                for (int cursor = index; cursor + 1 < end; cursor++) {
                    tokens.add(text.substring(cursor, cursor + 2));
                }
                index = end;
            } else if (isAsciiWordChar(current)) {
                int end = index;
                while (end < text.length() && isAsciiWordChar(text.charAt(end))) {
                    end++;
                }
                tokens.add(text.substring(index, end).toLowerCase(Locale.ROOT));
                index = end;
            } else {
                // 空白与标点直接跳过，所以生成的词里不可能带它们
                index++;
            }
        }
        tokens.removeAll(STOP_GRAMS);
        return List.copyOf(tokens);
    }

    /**
     * @param value 字符
     * @return 是否汉字（用 Unicode 脚本判断，比手写码点区间可靠）
     */
    private static boolean isChinese(char value) {
        return Character.UnicodeScript.of(value) == Character.UnicodeScript.HAN;
    }

    /**
     * @param value 字符
     * @return 是否是 ASCII 字母或数字（Redis / HashMap / 50ms 这类整段当一个词）
     */
    private static boolean isAsciiWordChar(char value) {
        return (value >= 'a' && value <= 'z') || (value >= 'A' && value <= 'Z') || (value >= '0' && value <= '9');
    }

    /**
     * 截断片段正文（超出加省略号）。
     *
     * @param content 正文
     * @return 截断后的正文
     */
    private static String abbreviateContent(String content) {
        if (content == null) {
            return "";
        }
        String singleLine = content.replaceAll("[ \\t]+", " ").trim();
        return singleLine.length() <= MAX_CHUNK_CHARS
                ? singleLine
                : singleLine.substring(0, MAX_CHUNK_CHARS) + "…";
    }

    /**
     * @param loaded 片段
     * @return 不同文件的个数（只用于启动日志）
     */
    private static long countDocuments(List<Chunk> loaded) {
        return loaded.stream().map(Chunk::file).distinct().count();
    }

    // ==========================================================
    // 内部数据结构
    // ==========================================================

    /**
     * 一个知识库片段（某个 markdown 的某个 {@code ##} 小节）。
     *
     * <p>为什么用包级可见的嵌套 record 而不是 {@code model/} 下的公开类：
     * 它不是接口契约的一部分，只在本包内（RagService ↔ ScoringService）传递，
     * 放进 model 反而会让别人以为它是对外 DTO。</p>
     *
     * @param docTitle 文档标题（frontmatter title，缺失时是文件名）
     * @param position 岗位 id
     * @param section  小节名（## 后面的文字）
     * @param file     展示路径，形如 knowledge_base/java-backend/redis_cache.md
     * @param content  小节正文（不含标题行）
     * @param tags     标签
     */
    record Chunk(String docTitle, String position, String section, String file, String content, List<String> tags) {
    }

    /**
     * frontmatter 解析结果。
     *
     * @param fields 只含 title/position/tags 的字段表
     * @param body   去掉 frontmatter 之后的正文
     */
    private record FrontMatter(Map<String, String> fields, String body) {
    }

    /**
     * 打了分的片段。
     *
     * @param chunk 片段
     * @param hits  命中的词数（用来做命中门槛判断和排错）
     * @param score 相关性分数
     */
    private record ScoredChunk(Chunk chunk, int hits, double score) {
    }
}
