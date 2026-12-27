# 许可证迁移准备

更新于 2026-12-27。本清单对应 PR #28 的提案提交
`121900211f5cac44e3b4ee8b65310c83d736e22e`。
当前分支继续使用根目录 `LICENSE` 中的 GPLv3，本清单不构成重新授权。

## 拟采用的文本

- 提案为 MITNC-1.0，包含对特定主体的使用限制。
- PR 引用的上游文本固定在 `the-shop/mitnc` 的
  `c60939f0d38bcd3368c16680de33d2cf96adb87a`。
- 已发布版本保留其发布时的许可与署名。
- 原始 GPLv3 文本和第三方声明继续随相关源码及制品分发。

## 待确认的授权范围

| 来源或范围 | 已核实的情况 | 后续处理 |
| --- | --- | --- |
| 维护者原创代码 | 维护者可以确认自己拥有权利的内容 | 记录同意范围及对应提交 |
| PR #4，提交 `ddca7b7c64a43de706bf621c329987c66db4e1dc` | 外部贡献者 `rtiags` 的合并提交 | 核对相关权利人及重新授权同意记录 |
| `lc-performance`、LagFixer 移植 | PR #28 已保留 GPLv3 | 保留原许可、署名与来源 |
| `lc-qqauth` | 第三方声明记载共同开发来源 | 核对共同贡献者的授权范围 |
| `lc-structures-web` | PR #28 已保留 GPLv3 | 保留原许可和贡献记录 |
| API、核心及 GPL 模块的组合分发 | 核心会合并 API 类并内置 essentials 模块 | 在切换发布许可前确认组合制品的许可安排 |

PR #4 的修改范围不限于结构桥接模块。以下路径也需要纳入核对，
历史上的 `lbr-` 前缀已在当前树中改为 `lc-`。

- `lc-api/src/main/java/com/lunarboreal/api/service/NativeGeneratorDelegate.java`
- `lc-core/build.gradle.kts`
- `modules/lc-terrain/src/main/java/com/lunarboreal/terrain/nms/NativeTectonicBridge.java`
- `modules/lc-terrain/build.gradle.kts`
- `web-ui/src/locales/en-panel.js`
- 根构建、打包脚本、CI 和对应文档。

上面的清单用于定位授权核对范围，不能据此断言每个文件的全部内容
都来自某位贡献者。具体范围应结合提交差异及后续修改确认。

## 打包调整

PR #28 当前仅为三个模块选择 GPLv3，其余 JAR 自动携带新的根许可证。
在授权范围未确认前，不能把“未列入三个模块”视为“已同意改证”。

后续打包应依据确认后的范围逐项分配许可，并检查实际合并的内容。
`LunarCore` 核心制品同时含 API 类与内置模块，单看项目名无法确定
整个 JAR 的许可范围。源码包、核心包、独立模块、WebUI 和 AstrBot
插件都应保留各自适用的许可与第三方声明。

## 迁移状态

- [x] 固定提案文本和提交。
- [x] 找出三个 GPL 模块之外的外部贡献路径。
- [x] 找出核心合并 API 和内置模块的打包边界。
- [ ] 收齐并记录相关权利人的重新授权同意。
- [ ] 确认核心与 GPL 内容的组合分发安排。
- [ ] 按已确认范围调整许可证、文档和制品。
- [ ] 对发布包中的许可内容进行验证后发布。
