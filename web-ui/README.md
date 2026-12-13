# LunarCore 琉月 Web 面板（web-ui）

Vue 3 + Vite + Vue Router + Pinia + Element Plus，图标 lucide-vue-next。构建产物 `dist/` 会被根项目打包进插件 jar 的 `web/` 目录，由插件内置的 Javalin 服务器提供。

面板默认跟随系统配色。可在登录页或顶栏切换主题与语言。Ctrl / Cmd + K 搜索当前账号可见的功能，方向键选择结果，Enter 打开。仪表盘的五张图表可联动查看同一时刻的数据，控制台支持用 Enter 和 Shift + Enter 跳转到匹配的日志。

背包沿用原有图集，`materials-26.4.png` 为新增的 28 个物品 ID 补充独立图标。开关和面板交互参考 DawnUI 的节奏，使用 Vue 与 CSS 实现，支持系统减少动态效果设置。

## 构建

```bash
cd web-ui
npm ci            # 首次或依赖变更后（使用 package-lock.json）
npm run build     # 输出到 web-ui/dist
cd ..
./gw.sh build     # 打包插件，dist 会进入 jar 的 web/
```

若 Windows 上构建时报 `esbuild ... remove .../Temp/esbuild-xxx: Access is denied`，可将临时目录指向可写位置后重试：

```powershell
$env:TEMP="D:\dsh work\_tools\tmp"; $env:TMP=$env:TEMP; npm run build
```

## 开发

```bash
npm run dev       # http://localhost:5173 ，/api 与 /ext 代理到 http://127.0.0.1:8765
LC_API=http://服务器:8765 npm run dev   # 代理到其它地址
```

## 部署说明

- `vite.config.js` 中 `base: './'`：后端在返回 `index.html` 时注入 `<base href="{base-path}/">` 和
  `window.__LC_BASE__`，因此同一份构建产物可部署在任意 `web.base-path`（如 nginx 反代到 `/lc`）。
- 前端路由使用 HTML5 history，后端对未知路径回退到 `index.html`。

## 目录

| 路径 | 说明 |
|---|---|
| `src/api.js` | HTTP 客户端（JWT Bearer）、WebSocket（`/api/ws?token=`，`{"op":"sub","topic":"console"}` 订阅） |
| `src/stores/` | 登录态 / 权限判断（支持 `*`、`economy.*`、`*.view`、`-node`），主题与扩展面板列表 |
| `src/views/` | 内置页面：登录、仪表盘、玩家、控制台、服务器操作、模块、插件、操作日志、核心配置、账号与角色、个人设置 |
| `src/views/PanelView.vue` | 通用 WebPanel 渲染器入口（`/panel/:namespace/:id`） |
| `src/components/panel/` | Table / Form / Stats 区块、字段输入、行/工具栏操作执行器 |
| `src/components/inventory/` | 在线玩家的 41 槽物品查看、编辑与冲突处理 |
| `src/components/teleport/` | NPC 随机传送世界的每日开放计划 |

## 玩家背包与世界开放计划

玩家管理中的“背包”入口需要 `core.players.inventory.view`，修改另需 `core.players.inventory.manage`。玩家必须在线；历史列表中的离线玩家入口禁用。主背包、快捷栏、装备和副手按 Minecraft 槽位排列，物品名称支持 MiniMessage 或颜色代码，数量、耐久损耗和附魔可单独保存。附魔等级范围为 1–255，冲突和不适用的组合仍由服务端拒绝。物品类型与自定义数据只读，保存前确认，正在游戏中变化的槽位会返回冲突并要求重新读取。

在“传送系统 → 设置 → NPC 世界开放时间”中选择世界，可以设置时区及每天最多 32 个开放时段。支持跨午夜，勾选“结束于 24:00”可设置全天等时段。需要 `teleport.manage` 保存；关闭定时限制后恢复原有 NPC 入口规则，普通 `/rtp` 不受此开关限制。

手机端的玩家列表采用分行操作，背包的九列网格在自身区域内滚动。页面转场先结束旧页面再显示新页面，弹窗和菜单各自只执行一次入场动画。系统减少动态效果、低内存或低 CPU 设备、浏览器省流模式会自动降低动效并停用昂贵的外观资源；管理员保存的外观偏好保持不变。

## WebPanel 渲染约定（与 `lc-api` 中 `WebPanel` Javadoc 一致）

- **Table**：`GET endpoint?page=&size=&q=&sort=&order=` → `{"total":N,"items":[...]}`（也接受直接返回数组）。
  列类型：`text number money datetime(毫秒) bool player(UUID 或名字，mc-heads.net 头像) tag(字符串或数组) duration(毫秒)`。
  `sortable` 列为服务端排序。
- **Action**：`confirm` 文本中的 `{列key}` 会替换为行数据；`endpoint` 中的 `{列key}` 会被 URL 编码替换；
  有 `fields` 时先弹窗收集；请求体 `{"row":{...}, ...字段}`（工具栏操作 row 为 `{}`）；`method=GET` 时字段作为查询参数。
  响应 `{"ok":true,"message":"..."}` 显示提示，`{"ok":false}` 显示警告，4xx/5xx 显示 `error`。
  `permission` 不满足时隐藏按钮。
- **Form**：`GET loadEndpoint` → `{字段:值}`；`POST saveEndpoint` 提交 `{字段:值}`。字段类型
  `text number bool select textarea password player duration("1d2h" 原样提交) datetime(毫秒时间戳) code`。
- **Stats**：`GET endpoint` → `[{"label","value","icon","hint"?}]`，`refresh(秒)` 定时刷新。
- **Iframe**：`url` 以 `/` 开头视为站内路径（自动加 base-path），相对路径视为 `/ext/{namespace}/...`。
- **Text**：简易 Markdown（标题、列表、引用、代码、表格、链接、图片），HTML 会被转义。
- `span` 1-24 栅格；`icon` 为任意 lucide 图标名（kebab-case，如 `gavel`、`pickaxe`），找不到时回退 `box`。
