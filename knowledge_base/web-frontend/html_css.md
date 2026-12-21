---
title: HTML/CSS 布局
position: web-frontend
topic: HTML/CSS
tags: [HTML/CSS, 布局, 盒模型]
difficulty: 2
source: 团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档
---

## 核心概念

HTML 语义化用 header、nav、main、article、section 等标签表达结构，利于无障碍、SEO 和可维护性。

盒模型由 content、padding、border、margin 组成，box-sizing 切换 width 是否包含内边距和边框，border-box 更直观。

布局常用 flex 和 grid。flex 适合一维排列，grid 适合二维网格；居中可用 flex 的 justify-content 和 align-items。

BFC 是独立渲染区域，可清除浮动、阻止 margin 塌陷、防止被浮动元素覆盖。

## 校招常见提问

- 语义化标签有什么好处？
- 标准盒模型和 IE 盒模型区别？
- 如何实现水平垂直居中？
- BFC 是什么有什么用？
- flex 和 grid 怎么选？

## 答题要点

- 语义化利于屏幕阅读器和 SEO
- 常见语义标签 header nav main article
- 盒模型含内容内边距边框外边距
- border-box 的 width 含内边距和边框
- flex 适合一维排列，grid 适合二维
- flex 居中用 justify-content 和 align-items
- BFC 是独立渲染区域互不影响
- overflow 非 visible 可触发 BFC
- BFC 可清除浮动阻止 margin 塌陷
- 图片设 max-width 100% 防溢出

## 优秀回答范例

盒模型分标准和 IE 两种。标准盒模型里 width 只是内容宽，实际宽度还要加 padding 和 border；IE 盒模型里 width 已经包含了内边距和边框。用 box-sizing 切换，content-box 是标准，border-box 是 IE 模型。我习惯全局设成 border-box，这样设多宽就是多宽，算布局直观很多，尤其百分比布局不容易溢出。外边距 margin 不管哪种模型都不算在 width 里。

## 常见错误回答

- 把 margin 算进 width 里
- 说语义化只是为了好看
- 认为 flex 不能做多列布局
- 不知道 BFC 能清除浮动
