package com.group.aiinterviewer.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * 报告里的一条知识库引用。
 *
 * <p>解决的问题：评分时用到了团队整理的知识库片段（RAG），报告要告诉学生"这条点评依据的是哪份资料"，
 * 这样点评才可信、也能引导学生自己去读。T-A-06 接入检索前，{@code references} 恒为空数组。</p>
 *
 * @param title 片段标题（对应知识库 md 的 frontmatter title）
 * @param file  文件相对路径，例如 knowledge_base/java-backend/redis_cache.md
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonPropertyOrder({"title", "file"})
public record Reference(String title, String file) {
}
