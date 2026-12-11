# 御戎 AI 协作规范

修改前阅读本文件及相关专题文档。项目入口与构建方式见 [README.md](README.md)。

## 工程入口

- `shared/src/commonMain` 存放 Compose UI、业务状态和协议。Android、iOS、Desktop/JVM、JS、WasmJS 实现放在对应的 `*Main`。共享改动应保持各目标可编译。
- `androidApp` 与 `desktopApp` 提供宿主和平台能力注入。`iosApp` 是 SwiftUI 宿主，`webApp` 提供 JS 和 WasmJS 入口，`navigationReceiverSimulator` 是独立的 JVM 仪表投屏接收模拟器。
- Kotlin 入口相对于 `shared/src/commonMain/kotlin/top/ghhccghk/yadea/`。导航查阅 `ui/MainNavigation.kt`、`ui/screens/MainScreen.kt` 和 `ui/components/UiShell.kt`。按业务查阅 [车辆开发指南](docs/vehicle/README.md) 和 [功能矩阵](docs/agent/FEATURE_MATRIX.md)。

## 双主题与导航

- 共用一份业务页面、状态和回调。`UiThemeStyle.Miuix` 与 `UiThemeStyle.Material3` 分别使用原生控件。默认 Miuix，经「更多 → 应用设置」即时切换，保留当前导航与业务状态。
- 业务页面使用 `AppDesign` 和 `App*` 语义组件，视觉分支由组件内的 `AppStyleContent` 等机制处理。新增能力先扩展共享组件。使用明确的 import 或别名，两套 `LocalContentColor` 在各自分支处理。组件使用语义参数，并保持相同的回调时机、启用状态和提交行为。`modifier` 作用于最外层可布局节点，语义图标提供描述，开关、选项和导航保留无障碍角色。
- `MainNavigation` 的路由栈统一处理「车辆 / 连接 / 更多」及子页返回。窄屏用底栏，宽屏用侧栏。Miuix 由原生顶部栏承担标题，Material 3 保留页面内标题。应用设置使用 `AppAdaptiveTwoColumn`，窄屏单栏、宽屏双栏。页面水平方向只消费一次 `AppDesign.dimensions` 中的留白。详见 [共享 UI 指南](docs/ui/README.md)。

## 外观、设置和平台能力

- `AppAppearance` 是统一外观配置，保持界面风格、深浅色、颜色来源、种子色、预设、调色板、AMOLED 和动画的字段语义。Compose 通过 `rememberAppAppearance(AppPreferences)` 异步更新。扩展外观时先维护模型和设置 key，再接入 `AppTheme`。
- `AppPreferenceKeys` 定义 key、类型和默认值。`AppPreferences` 负责 schema、编解码、错误回退和 Flow。保持已发布 key 和类型，损坏值与未知枚举使用安全默认值，未来 schema 保留数据并阻止覆盖。默认值、迁移和未来版本保护须有测试覆盖。
- 设置 I/O 统一经 `PreferenceStore` 的 `read/observe/write/delete/clear`，平台后端只清理应用自身的 key。Android 注入 `AndroidSecretStore` 存储认证 token，处理旧值迁移和失败。会话更新或清理失败时重新读取实际存储状态并提示。见 [工程审计](docs/agent/PROJECT_AUDIT.md)。
- Android 提供车辆 BLE。JVM、iOS、JS、WasmJS 使用 `UnsupportedBleAdapter`。先扩展 `BleCapabilities` 和共享契约，再接平台实现，通过 `BleErrors` 表达失败。Android/JVM 实现字符串请求体的 HTTP 及 TCP/UDP，iOS/JS/WasmJS HTTP 使用 `UnavailableHttpTransport`，TCP/UDP 目前不可用。见 [BLE 与平台传输](docs/vehicle/ble-platform-capabilities.md)。

## 车辆状态与设置

- 车辆行为的本地参照为 `F:\android app code\YadeaHook\temp_smali`。命令 ID、参数域、帧长、位域、读写分支与回执须有 Smali 或抓包依据。证据不足的写入降级为只读、禁用或隐藏。UI 修改严守 BLE、Wi-Fi、投屏、帧发送、音效传输和 OTA 协议边界。
- 车辆首页通过 `VehicleHomeStatusPolicy` 按 VIN 选择实时 TTP、最近云端上报或符合条件的离线缓存。状态来源、缓存和可执行车控条件各自判断。首页与 Android 小组件共用 `VehicleLockStateResolver`。
- 设置项、分组、排序和权限来自当前 VIN 的 `selectBikeSettingByVin` 响应中的 `bikeConfigVos`。`isAuth=false` 为只读，缺少该字段按未禁止处理。`izLab=0`、`isUserLabFun` 和实验室入口依目录归组。同一 confId 的多个控件使用独立稳定 ID，例如 `cloud:64:adaptive`。X1 编号 `001/002/003` 保留字符串。
- 按设置项和已验证通道分流。通用 `CloudCarSettingWriter` 在 BLE 已连接且存在合法映射时先尝试 `MappedCarSettingWriter`，BLE 不可用或失败时仅对支持的条目尝试云端。纯云端项及电子围栏、定位、休眠、密码、联系人等按各自流程门控并处理结果。修改命令映射时同步核对 `VehicleSettingCommands`、`VehicleSettingFrameEncoder` 和状态回读。
- `CarSettingsController` 按 VIN、加载代次和新鲜观察隔离异步结果。配置值、草稿、提交值、缓存、实时 `TtpInfo.extended` 与确认分别保存。写入失败或需要确认却超时时按条目约定回滚并提示。BLE 提交、云端接受、车辆确认分别记录。车辆确认须有该流程的回执或新鲜回读。关闭 TCS/ABS 等安全功能前二次确认。
- 安全限速 0 为不限速，非零最低 15 km/h。充电功率范围 200–1000 W。微信互联保持隐藏。见 [车辆设置矩阵](docs/agent/vehicle-settings/VEHICLE_SETTINGS_MATRIX.md)、[证据索引](docs/agent/vehicle-settings/VEHICLE_SETTINGS_EVIDENCE.md) 和 [已知缺口](docs/agent/vehicle-settings/VEHICLE_SETTINGS_ISSUES.md)。
- confId 41/88 共用两层自定义音效界面。第一层含开关、周次数与分类，第二层在独立 `AppBottomSheet` 列出当前分类的资源。Android 通过 `SoundPreviewPlayer` 试听，其余平台隐藏试听入口。本地二进制上传待接入，保留添加已有音频 URL 的路径。

## 主题图、仪表与投屏

- 车辆背景先切换到当前 VIN 的缓存再异步刷新。优先使用动态 `bannerVehicleBgImg`，其次云端 `loveCarImgUrl`，最后纯色。定制款依据该 VIN 的动态主题是否含 `bannerVehicleBgImg`。联动角色覆盖只持久化本机，有「跟随云端」入口。车身图用 `skinPicUrl`，缺失时回退 `imgUrl`。
- 车辆背景取色跟踪实际背景 URL。角色、VIN 或深浅色变化导致 URL 变化时重新取色。图片采用跨平台资源解码，平台实现负责下载。无可解码背景时禁用该选项，缺图或取色失败时回退保存的种子色。提取值只影响当前渲染。
- 实体仪表的本地皮肤生成、预览、导出和上传分别处理。云端皮肤目录受 VIN、车型、账号和配置项门控，Android 已接入下载校验。云端包的应用与恢复默认仍须核实独立事务和仪表回执。见 [仪表皮肤](docs/vehicle/instrument-skin-completion-plan.md)。
- 投屏能力由 `FrameSourceCapability` 表达。Android 将 `content/file` 与 `http/https/rtsp` 分流。CarWith、CarLife+ 通过 Android 车联帧源提供画面和本机触控，可用性依赖设备组件和会话。前台服务和音频路由留在平台层。遵守协商帧率，落后时丢弃过期播放槽。见 [车辆开发指南](docs/vehicle/README.md)。

## 验证与提交

文档变更检查相对链接和 `git diff --check`。共享 UI 或业务代码变更编译 JVM、JS 和 WasmJS。涉及 Android 或 Desktop 时追加相应构建。Windows 使用现有 Gradle 缓存，iOS 运行或打包使用 macOS/Xcode。

```powershell
$env:GRADLE_USER_HOME = "C:\Users\DozenOregano696\.gradle"
.\gradlew.bat :shared:compileKotlinJvm :shared:compileKotlinJs :shared:compileKotlinWasmJs
.\gradlew.bat :androidApp:assembleDebug :desktopApp:build
```

- `:shared:compileTestKotlinJvm` 只编译测试源码。`:shared:jvmTest` 在用户明确要求且测试无需真实网络或车辆时执行。用户要求「不要运行测试」时，跳过 JVM 测试及真实登录、云端请求、车辆写入、OTA 和音效上传等测试。
- UI 结构变更检查双主题、浅深色、首次显示、主题及页面切换、宽窄屏、长文本和禁用状态。有可运行环境时做视觉检查。分别报告实际执行过的静态检查、编译、测试、真机和实车验证。
- 提交前检查 `git status --short`、`git diff --check` 和最终提交范围。独立变更用明确 pathspec 单独提交。保护用户已经暂存及未跟踪的文件，尤其是原始证据、APK、截图、日志和构建产物。清理文档时先迁移有效内容，再按明确路径删除旧稿。保持既有提交历史。
