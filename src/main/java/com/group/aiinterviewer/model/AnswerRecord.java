package com.group.aiinterviewer.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.ArrayList;
import java.util.List;

/**
 * 一条作答记录（学生对某一轮问题的回答）。
 *
 * <p>解决的问题：评分报告要还原"学生每题怎么答的、被追问了什么、是不是放弃了"，
 * 所以每次提交作答都要留一条账。T-A-05 生成 qa_history 时直接用这个列表。</p>
 *
 * <p>为什么不用 record：同一条记录在决策过程中会被回填 feedback / abandoned /
 * followUps（先记账，再写决策结果），必须可变。</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AnswerRecord {

    /** 题目 id。 */
    private String qid;

    /** 当时的题干（题库以后改了也能还原现场）。 */
    private String question;

    /** 学生这次提交的作答文本。 */
    private String answer;

    /** 本次作答的点评语（规则层或模型层给的）。 */
    private String feedback;

    /** 这道题上问出去的追问文本，按顺序追加。 */
    private List<String> followUps = new ArrayList<>();

    /** 是否判定为"放弃作答"（答太短或说不知道/跳过）。 */
    private boolean abandoned;

    /**
     * 本次作答属于这道题的第几轮（1 = 首次作答，2 = 第一次追问后的作答……）。
     * 换算公式：round = 1 + 作答前该题的追问次数。
     */
    private int round;

    /**
     * 无参构造器，Jackson 反序列化需要。
     */
    public AnswerRecord() {
    }

    /**
     * 便捷构造器：新记一条作答时用。
     *
     * @param qid      题目 id
     * @param question 题干
     * @param answer   作答文本
     * @param round    第几轮
     */
    public AnswerRecord(String qid, String question, String answer, int round) {
        this.qid = qid;
        this.question = question;
        this.answer = answer;
        this.round = round;
    }

    public String getQid() {
        return qid;
    }

    public void setQid(String qid) {
        this.qid = qid;
    }

    public String getQuestion() {
        return question;
    }

    public void setQuestion(String question) {
        this.question = question;
    }

    public String getAnswer() {
        return answer;
    }

    public void setAnswer(String answer) {
        this.answer = answer;
    }

    public String getFeedback() {
        return feedback;
    }

    public void setFeedback(String feedback) {
        this.feedback = feedback;
    }

    public List<String> getFollowUps() {
        if (followUps == null) {
            followUps = new ArrayList<>();
        }
        return followUps;
    }

    public void setFollowUps(List<String> followUps) {
        this.followUps = followUps == null ? new ArrayList<>() : followUps;
    }

    public boolean isAbandoned() {
        return abandoned;
    }

    public void setAbandoned(boolean abandoned) {
        this.abandoned = abandoned;
    }

    public int getRound() {
        return round;
    }

    public void setRound(int round) {
        this.round = round;
    }
}
