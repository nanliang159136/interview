package com.group.aiinterviewer.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * data/questions.json 的顶层结构（version / updated_at / questions）。
 *
 * <p>解决的问题：题库文件除了题目数组，还带版本号和更新日期。
 * 有了这个对象，服务启动时可以把版本号打进日志 —— 答辩演示时能一眼看出
 * "现在用的是哪一版题库"，题库更新后也能确认服务是不是读到了新文件。</p>
 *
 * @param version   题库版本号，B 每改一次内容应该加 1
 * @param updatedAt 最后更新日期，例如 2026-12-12
 * @param questions 题目列表
 */
public record QuestionsFile(
        int version,
        @JsonProperty("updated_at") String updatedAt,
        List<Question> questions) {

    /**
     * 紧凑构造器：questions 兜底为空列表，避免调用方还要判空。
     */
    public QuestionsFile {
        questions = questions == null ? List.of() : List.copyOf(questions);
    }
}
