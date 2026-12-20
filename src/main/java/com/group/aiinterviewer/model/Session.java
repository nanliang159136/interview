package com.group.aiinterviewer.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.ArrayList;
import java.util.List;

/**
 * 一次面试会话的全部状态（会话的"账本"）。
 *
 * <p>解决的问题：面试是跨多次请求的过程（创建 → 取题 → 作答 → 追问 → 结束），
 * 后端必须记住"这个会话出过哪些题、当前停在哪道题、这道题追问了几次、学生答了什么"。
 * 本项目不引数据库，所以这些状态就放在这个对象里，同时落盘成
 * {@code sessions/{id}.json}，服务重启也不丢。</p>
 *
 * <p><b>为什么不用 record</b>：record 是不可变的，而会话状态在一次面试里要被反复修改
 * （追加答案、切换当前题、追问次数 +1）。用普通类 + getter/setter 才是对的。</p>
 *
 * <p><b>线程安全的坑（答辩常问）</b>：{@code SessionStore} 里用的是 ConcurrentHashMap，
 * 但那只能保证"多个线程同时 map.get/put 不会把 map 搞坏"，
 * <b>并不保证同一个 Session 对象内部的 ArrayList 被并发修改是安全的</b>。
 * 所以凡是"读-改-写"同一会话的地方（取题、作答），都必须
 * {@code synchronized (session)} 把整个操作包起来。Map 安全 ≠ 对象内部状态安全。</p>
 *
 * <p>@JsonIgnoreProperties(ignoreUnknown = true)：将来 T-A-05 给会话加上 report 等新字段后，
 * 读取老版本落盘文件也不会因为"多了一个不认识的字段"而报错。</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class Session {

    /** 会话 id：8 位小写十六进制，例如 a1b2c3d4。 */
    private String id;

    /** 岗位：java-backend / web-frontend / qa-test / data-dev。 */
    private String positionId;

    /** 创建时间（epoch 毫秒），T-A-05 用它算 duration_seconds。 */
    private long createdAt;

    /** 已经出过的题目 id，按出题顺序；用来避免重复抽题、也用来算题号 index。 */
    private List<String> asked = new ArrayList<>();

    /** 当前正在作答的题目 id；还没出过题时为 null。 */
    private String currentQid;

    /** 当前这道题已经被追问了几次，上限 2；换题时归零。 */
    private int followUpCount;

    /** 作答记录，按提交顺序。 */
    private List<AnswerRecord> answers = new ArrayList<>();

    /** 面试是否已结束（结束标记）；报告由 T-A-05 生成。 */
    private boolean finished;

    /** 评分报告，T-A-05 生成后缓存在这里（幂等：重复调用 finish/report 直接拿它）。 */
    private Report report;

    /**
     * 无参构造器：Jackson 反序列化（读取 sessions/*.json）需要它。
     */
    public Session() {
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getPositionId() {
        return positionId;
    }

    public void setPositionId(String positionId) {
        this.positionId = positionId;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(long createdAt) {
        this.createdAt = createdAt;
    }

    public List<String> getAsked() {
        if (asked == null) {
            // 兜底：老文件里没有这个字段时也要能用，避免 NPE
            asked = new ArrayList<>();
        }
        return asked;
    }

    public void setAsked(List<String> asked) {
        this.asked = asked == null ? new ArrayList<>() : asked;
    }

    public String getCurrentQid() {
        return currentQid;
    }

    public void setCurrentQid(String currentQid) {
        this.currentQid = currentQid;
    }

    public int getFollowUpCount() {
        return followUpCount;
    }

    public void setFollowUpCount(int followUpCount) {
        this.followUpCount = followUpCount;
    }

    public List<AnswerRecord> getAnswers() {
        if (answers == null) {
            answers = new ArrayList<>();
        }
        return answers;
    }

    public void setAnswers(List<AnswerRecord> answers) {
        this.answers = answers == null ? new ArrayList<>() : answers;
    }

    public boolean isFinished() {
        return finished;
    }

    public void setFinished(boolean finished) {
        this.finished = finished;
    }

    public Report getReport() {
        return report;
    }

    public void setReport(Report report) {
        this.report = report;
    }
}
