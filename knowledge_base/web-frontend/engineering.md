---
title: 工程化与打包
position: web-frontend
topic: 工程化
tags: [工程化, 打包, Webpack]
difficulty: 2
source: 团队整理（AI 辅助起草 + 人工校对），参考牛客高频考点与官方文档
---

## 核心概念

构建工具做转译、打包、压缩、代码分割。Webpack 先打包再启动，Vite 开发时基于 ESM 按需编译，启动和热更新更快。

loader 处理非 JS 文件，plugin 扩展构建流程。tree-shaking 去掉没用到的代码，代码分割按需加载。

Babel 把新语法转成兼容旧环境的代码，需配 browserslist 指定目标浏览器，新 API 用 polyfill 补齐。

source map 帮助调试压缩后的代码，生产环境要控制是否暴露。

## 校招常见提问

- Webpack 和 Vite 区别？
- loader 和 plugin 区别？
- tree-shaking 是什么？
- Babel 的作用？
- 怎么做代码分割？

## 答题要点

- Webpack 先打包成 bundle 再启动
- Vite 基于 ESM 按需编译启动快
- Vite 依赖预构建用 esbuild
- Vite 生产用 Rollup 打包
- loader 处理文件转换
- plugin 扩展构建整个流程
- tree-shaking 移除未使用代码
- 代码分割按需加载减小首屏
- Babel 转译新语法配 browserslist
- source map 映射压缩代码便于调试

## 优秀回答范例

Webpack 开发时要把所有模块打包成 bundle 再启动，项目大了慢；Vite 利用浏览器原生 ESM，请求哪个模块现场编译哪个，冷启动和热更新都很快，依赖预构建用 esbuild。生产环境 Vite 用 Rollup 打包。Webpack 的优势是生态成熟、loader 和 plugin 丰富，复杂定制场景资源多。新项目我倾向 Vite，有历史包袱或特殊需求就用 Webpack。

## 常见错误回答

- 说 Vite 开发时也要先打完整包
- 把 loader 和 plugin 当成一回事
- 认为 tree-shaking 能删掉所有无用代码
- 说 Babel 只压缩代码
