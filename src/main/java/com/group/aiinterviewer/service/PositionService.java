package com.group.aiinterviewer.service;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 岗位数据服务。
 *
 * <p>解决的问题：岗位固定为四个、且内容固定，没必要进数据库（本项目明确不引数据库）。
 * 所以直接把岗位写成常量放在这里，Controller 只负责"把结果返回出去"。
 * 这样写的好处：数据只有一个来源，前端拿到的字段顺序、focus 数组内容永远一致，
 * 不会出现"改了一处忘了改另一处"。</p>
 *
 * <p>为什么放在 service 而不是 controller：任务卡要求常量不要散落在控制器里，
 * 而且后续 T-A-05 生成报告时要用 position 名称，也是从这里取。</p>
 */
@Service
public class PositionService {

    /**
     * 岗位对象。
     *
     * <p>record 的组件顺序就是 JSON 字段顺序，所以这里的顺序必须和契约一致：
     * id → name → description → focus。</p>
     *
     * @param id          岗位标识，前端提交会话时用这个值
     * @param name        岗位中文名
     * @param description 一句话说明
     * @param focus       考察方向，顺序即前端展示顺序
     */
    public record Position(String id, String name, String description, List<String> focus) {
    }

    /**
     * 岗位列表响应体，对应契约里的 {"positions": [...]} 外壳。
     *
     * @param positions 岗位数组
     */
    public record PositionList(List<Position> positions) {
    }

    /**
     * 四个岗位的固定数据 —— 字段值、顺序、focus 数组内容照抄接口契约。
     * List.of(...) 生成的是不可变列表，防止被别处误改。
     *
     * <p>为什么后来从两个扩到四个：赛题只要求 ≥2 个岗位，但四个岗位能让"岗位化"更可信；
     * 四个岗位方向数一致（各 7 个）、知识库各 15 篇，题量为 java-backend / qa-test / data-dev 各 40 题、
     * web-frontend 45 题；共用同一套评分维度，报告的四维分数可以横向比较。</p>
     */
    private static final List<Position> POSITIONS = List.of(
            new Position(
                    "java-backend",
                    "Java 后端开发",
                    "面向校招 Java 后端岗位的模拟面试",
                    List.of("Java 基础", "并发与线程池", "JVM", "Spring", "MySQL", "Redis", "系统设计")
            ),
            new Position(
                    "web-frontend",
                    "Web 前端开发",
                    "面向校招 Web 前端岗位的模拟面试",
                    List.of("HTML/CSS", "JavaScript 核心", "浏览器渲染", "网络与缓存",
                            "框架原理", "工程化", "性能优化")
            ),
            new Position(
                    "qa-test",
                    "测试开发工程师",
                    "面向校招测试开发岗位的模拟面试",
                    List.of("测试基础", "用例设计", "接口测试", "自动化与单元测试",
                            "数据库与SQL", "性能测试", "缺陷与流程")
            ),
            new Position(
                    "data-dev",
                    "数据开发工程师",
                    "面向校招数据开发岗位的模拟面试",
                    List.of("SQL 与优化", "数据建模", "Python 数据处理", "数仓与ETL",
                            "数据质量", "业务与指标", "大数据基础")
            )
    );

    /**
     * id → 岗位 的索引，避免每次查找都遍历列表。
     *
     * <p>为什么不用 Map.of：Map.of 最多 10 对参数，而且每加一个岗位都要手工补一项，
     * 忘了补就是运行期 NPE。改成从 POSITIONS 直接构建，岗位定义成为唯一事实来源。</p>
     */
    private static final Map<String, Position> POSITION_INDEX = POSITIONS.stream()
            .collect(Collectors.toUnmodifiableMap(Position::id, position -> position));

    /**
     * 简历匹配用的特征词（比 focus 更宽：focus 是给前端展示的方向名，这里是能出现在简历里的词）。
     *
     * <p>为什么单独维护：{@code focus} 里的「数据库与SQL」「数仓与ETL」这类方向名，
     * 学生简历里<strong>基本不会原样出现</strong>；只拿 focus 当关键词，降级判断会全部落空。
     * 所以这里在 focus 的基础上补技术名词，并且大小写不敏感匹配。</p>
     */
    private static final Map<String, List<String>> MATCH_SIGNALS = Map.of(
            "java-backend", List.of("后端", "java", "spring", "springboot", "mybatis", "mysql",
                    "数据库", "接口", "jvm", "并发", "线程池", "redis", "服务端", "sql"),
            "web-frontend", List.of("前端", "vue", "react", "html", "css", "javascript", "js",
                    "页面", "组件", "样式", "浏览器", "小程序", "webpack", "性能优化"),
            "qa-test", List.of("测试", "用例", "自动化", "selenium", "pytest", "jmeter", "断言",
                    "接口测试", "缺陷", "回归", "压测", "性能测试", "postman"),
            "data-dev", List.of("数据开发", "sql", "hive", "spark", "hadoop", "etl", "数仓",
                    "数据仓库", "pandas", "python", "指标", "数据质量", "维度建模")
    );

    /**
     * 取全部岗位（保持契约里的顺序）。
     *
     * @return 岗位列表响应体
     */
    public PositionList listAll() {
        return new PositionList(POSITIONS);
    }

    /**
     * 取某个岗位的简历匹配特征词（已转小写）。
     *
     * <p>给简历匹配的关键词降级用：模型不可用时靠它判断简历更像哪个岗位。
     * 找不到岗位时返回空列表，调用方按"0 命中"处理。</p>
     *
     * @param positionId 岗位 id，可能为 null
     * @return 小写特征词列表；岗位不存在时为空列表
     */
    public List<String> matchSignalsOf(String positionId) {
        List<String> signals = positionId == null ? null : MATCH_SIGNALS.get(positionId);
        if (signals == null) {
            return List.of();
        }
        return signals.stream().map(signal -> signal.toLowerCase(Locale.ROOT)).toList();
    }

    /**
     * 按 id 查岗位，后续创建会话、生成报告时用（传错 id 会得到空 Optional，由调用方决定报错）。
     *
     * @param positionId 岗位标识，可能为 null
     * @return 岗位，找不到时为空
     */
    public Optional<Position> findById(String positionId) {
        if (positionId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(POSITION_INDEX.get(positionId));
    }
}
