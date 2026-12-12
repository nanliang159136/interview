package com.group.aiinterviewer.service;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * 岗位数据服务。
 *
 * <p>解决的问题：岗位只有两个、且内容固定，没必要进数据库（本项目明确不引数据库）。
 * 所以直接把两个岗位写成常量放在这里，Controller 只负责"把结果返回出去"。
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
     * 两个岗位的固定数据 —— 字段值、顺序、focus 数组内容照抄接口契约。
     * List.of(...) 生成的是不可变列表，防止被别处误改。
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
                    List.of("HTML/CSS", "JavaScript 核心", "浏览器渲染", "网络与缓存", "框架原理", "工程化")
            )
    );

    /** id → 岗位 的索引，避免每次查找都遍历列表。 */
    private static final Map<String, Position> POSITION_INDEX =
            Map.of(POSITIONS.get(0).id(), POSITIONS.get(0), POSITIONS.get(1).id(), POSITIONS.get(1));

    /**
     * 取全部岗位（保持契约里的顺序）。
     *
     * @return 岗位列表响应体
     */
    public PositionList listAll() {
        return new PositionList(POSITIONS);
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
