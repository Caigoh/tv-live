# UI 视觉与操控规范

## 1. 配色参考
配色参考 `mytv-android` 公开的 Dark 主题常量（仅作配色参考，本项目为独立实现）：

| Token | 原版变量名 | 色值 | 本工程用途 |
| --- | --- | --- | --- |
| 主强调色 | `primaryDark` | `#9CCDE8` | 焦点描边、选中项胶囊底色、台号角标、强调标题 |
| 强调色上文字 | `onPrimaryDark` | `#003547` | 蓝底选中卡片上的深色文字 |
| 主色容器 | `primaryContainerDark` | `#004157` | 继续观看 Hero 卡渐变起点、收藏按钮底色 |
| 次容器 | `secondaryContainerDark` | `#3A4B55` | 选中态容器（预留） |
| 全局背景 | `backgroundDark` / `surfaceDark` | `#111415` | 所有页面底色、系统原生窗口底色 |
| 主文字 | `onBackgroundDark` / `onSurfaceDark` | `#E2E2E4` | 标题与正文 |
| 次要文字 | `onSurfaceVariantDark` | `#C0C7CD` | 节目名、分组名说明 |
| 弱边框/提示 | `outlineDark` | `#8B9297` | 底部按键提示、辅助说明 |
| 分隔线/容器描边 | `outlineVariantDark` / `surfaceVariantDark` | `#41484C` | 细边框、输入框描边 |
| 表面高亮 | `surfaceBrightDark` | `#37393B` | 聚焦卡片填充、Toast 背景 |

实现位置：`app/src/main/assets/web/css/tokens.css`。

## 2. 多端自适应断点（已实现并经截图验证）

| 档位 | 触发媒体条件 | 首页布局 | 频道选台布局 |
| --- | --- | --- | --- |
| 电视大屏 | `宽 >= 1201px 且 landscape`（1920×1080） | 3 列 Hero 大卡 + 横向最近观看大卡轨 + 横向分组卡轨 | 左 230px 分组 / 中 430px 频道列表 / 右自适应详情、线路与今日节目单 |
| 手机/平板横屏 | `宽 600~1200px landscape` 或 `高 <= 500px landscape` | 紧凑双列大卡，缩小边距 | 160px / 300px / 弹性右栏三栏紧凑布局；矮屏压缩行高保证节目单完整可见 |
| 手机竖屏 | `宽 < 600px` 或 `窄屏 portrait` | 继续观看大卡通栏 + 2×2 卡片网格，隐藏占宽状态胶囊 | 顶部分组横滑胶囊 + 紧凑线路/收藏操作卡 + 下方独立滚动频道列表；顶栏标题与搜索框分两行 |

**防溢出硬约束**：所有 Grid 轨道使用 `minmax(0, 1fr)` 而非裸 `1fr`（防止 flex/grid 子项默认 `min-width:auto` 把轨道撑破）；脚本 `scripts/capture-screenshots.mjs` 每次截图自动断言 `document.documentElement.scrollWidth <= window.innerWidth`。

## 3. 焦点与按键规则

- 所有可交互卡片/行/按钮标记 `data-focus` 与唯一 `data-key`。
- 方向键通过屏幕坐标计算最近邻（横向权重偏差系数 2.4，避免跨行斜跳），聚焦后自动滚动所有可滚动父容器使元素完整可见。
- 浏览器 DOM `keyCode` 与 Android `KeyEvent` 码同时兼容：
  - 上：`ArrowUp` / `38` / `19`；下：`ArrowDown` / `40` / `20`
  - 左：`ArrowLeft` / `37` / `21`；右：`ArrowRight` / `39` / `22`
  - OK：`Enter` / `13` / `23` / `66`；返回：`Backspace` / `Escape` / `8` / `27` / `4`（输入框内退格不拦截）
  - 菜单：`ContextMenu` / `m` / `82` / `131`；数字换台：`0~9` 键（支持 Android 数字键码 `7~16`）
