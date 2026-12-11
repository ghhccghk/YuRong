# 共享 UI 开发指南

## 目录与入口

| 位置（相对于共享包） | 职责 |
| --- | --- |
| `ui/theme/UiTheme.kt` | `AppAppearance`、主题切换、`AppDesign` token 和颜色过渡 |
| `ui/components/` | 双风格语义组件、Shell、反馈、弹窗和列表分组 |
| `ui/MainNavigation.kt`、`ui/screens/MainScreen.kt` | 主路由、初始入口、返回栈与页面装配 |
| `ui/screens/`、`ui/state/` | 业务页面、页面控制器与可观察状态 |
| `ui/platform/` | 返回手势、权限和平台反馈的共享边界 |

## 页面与组件

- 「车辆」为车辆主页与扩展信息，「连接」为设备与投屏，「更多」为诊断、车库、车辆设置、仪表、OTA、账号、应用设置和关于。子页标题栏与系统返回使用同一导航栈。横向空间充足时使用侧栏，宽窄屏共享路由。主题切换复用页面状态。
- Miuix 使用原生顶部栏标题，Material 3 保留页面内标题。Shell 负责系统栏与导航避让，滚动页面负责自身内容留白。页面水平边距统一使用 `AppDesign.dimensions.pageHorizontalPadding`。
- 页面优先使用 `AppSection`、`AppListRow` 和现有语义组件，明确主操作、标题、摘要、当前值和交互状态。动态条目保留稳定 key。`AppStatusChip` 用来呈现状态，具备操作的行只注册一次点击。加载、空态、失败和禁用原因用共享反馈组件表达。
- 应用设置用 `AppAdaptiveTwoColumn`，宽屏并列，窄屏按阅读顺序单栏排列。`AppHaptics` 在实际业务动作触发一次。投屏预览是独立的交互画布，预览视觉使用主题 token，裁切手势与帧发送职责分开。
- 外观经 `rememberAppAppearance` 接入 `AppPreferences`。界面切换和预览保持即时响应。主题配置、派生的界面颜色、持久化字段分别由各自层负责。

## 验证与参考

界面调整按 [AGENTS.md](../../AGENTS.md) 验证。视觉检查覆盖 Miuix / Material 3、浅深色、窄宽屏、长文本、禁用反馈和主题切换后的返回行为。历史 Android 审查样本存放在 [audit-screenshots](audit-screenshots)，涵盖连接、投屏、设置及早期主题切换现象。当前页面行为和跨平台视觉结果需在对应环境重新核实。

- [MeowUI 设计分析](meowui-design-analysis.md)
- [主题、取色与设置持久化分析](theme-persistence-analysis.md)
- [MeowUI 功能差距审计](meowui-docs-gap-audit.md)

- [Miuix 文档](https://compose-miuix-ui.github.io/miuix/zh_CN)与 [Miuix 源码](https://github.com/compose-miuix-ui/miuix)
- [MeowUI 源码](https://github.com/lingqiqi5211/MeowUI)

MeowUI 研究使用源码快照 `60bb989`，供语义组件设计参考。MeowUI 本身是 Android Library，跨平台界面使用项目版本目录中的 Miuix 实现。
