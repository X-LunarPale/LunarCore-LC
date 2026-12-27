# 许可证适用范围

更新于 2026-12-27。分范围许可方案。
根目录 `MITNC-1.0` 包含适用范围与 MITNC-1.0 正文，
原始 GPLv3 全文保存在 `LICENSE-GPL-3.0`。

## 本次变更

- LunarCore 原创内容增加 MITNC-1.0 许可。
- 保留既有 GPL 组合制品及对应源码的 GPL-3.0-only 授权。
- 未获得重新授权的外部贡献继续保留 GPL 授权。
- 已发布版本的许可同样变更。
- MITNC 排除条款不适用于 GPL 授权范围。

## 制品适用范围

| 项目或内容 | 本次处理 |
| --- | --- |
| `lc-api`、`lc-core` | JAR 主许可证继续为 GPLv3，保留外部贡献与组合分发授权 |
| `lc-terrain` | JAR 主许可证继续为 GPLv3，保留外部兼容接口贡献及各上游许可 |
| `lc-performance`、LagFixer 移植 | 继续使用 GPLv3，保留上游来源与署名 |
| `lc-qqauth` | 继续使用 GPLv3，保留共同开发来源 |
| `lc-structures-web` | 继续使用 GPLv3，保留外部贡献记录 |
| 其他经授权的原创模块 | 使用根目录的分范围 MITNC 许可，第三方声明继续有效 |
| 既有核心与 API、基础模块、WebUI 的组合制品及对应源码 | 保留 GPLv3 授权，不附加 MITNC 排除限制 |
| 已发布历史版本 | 不追溯修改其许可 |

每个新构建 JAR 同时携带 `META-INF/LICENSE-PROJECT`
和 `META-INF/LICENSE-GPL-3.0`，并在 `META-INF/LICENSE`
保留该制品的主许可证。发行包、模块包与源码包携带两份完整许可文本。

## 保留 GPL 授权的外部贡献

- `lc-api/src/main/java/com/lunarboreal/api/service/NativeGeneratorDelegate.java`
- `lc-core/build.gradle.kts`
- `modules/lc-terrain/build.gradle.kts`
- `modules/lc-terrain/src/main/java/com/lunarboreal/terrain/nms/NativeTectonicBridge.java`
- `modules/lc-qqauth/src/test/java/com/lunarboreal/qqauth/bridge/OneBotLifecycleTest.java`
- `modules/lc-structures-web/`
- `web-ui/src/locales/en-panel.js`
- `.gitattributes`、`.gitignore`、`build.gradle.kts`、`settings.gradle.kts`
- `.github/automation/README.md`、`.github/workflows/clean-build.yml`
- `package-alpha.py`、`package-release.py`、`tools/prepare-structures-market.py`
- `DEVELOPMENT.md`、`DEVELOPMENT.en.md`、`docs/README.md`、`docs/README.en.md`
- 中英文 `CLEAN-BUILD.md`、`INSTALL.md`、`STRUCTURES.md`、`STRUCTURES-VALIDATION.md`

保留上述贡献的 GPL 授权不表示每个文件的全部内容均由该贡献者创作。
后续若收到具体重新授权，可依据其明确范围调整本清单及构建规则。
