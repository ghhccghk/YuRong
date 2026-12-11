# 车辆功能开发指南

当前实现以仓库源码为准。原厂行为的本地参照为 `F:\android app code\YadeaHook\temp_smali`。按专题核对命令、参数、回读和结果，验证遵循 [AGENTS.md](../../AGENTS.md)。

## 专题入口

| 文档 | 内容 |
| --- | --- |
| [BLE 与平台传输](ble-platform-capabilities.md) | 平台能力、适配入口、身份边界和待验证项 |
| [连接](connection.md)、[车辆绑定](vehicle-binding.md)、[握手与鉴权](handshake.md) | 状态机、设备选择、绑定与鉴权生命周期 |
| [车辆协议](protocol.md)、[TTP 字段](ttpinfo-fields.md) | 控制帧与投屏帧的协议边界、字段、位域、哨兵与缩放 |
| [账号](auth.md) | 原 App 的登录、网关和会话证据。仓库会话契约见 [工程审计](../agent/PROJECT_AUDIT.md) |
| [设置矩阵](../agent/vehicle-settings/VEHICLE_SETTINGS_MATRIX.md)、[证据](../agent/vehicle-settings/VEHICLE_SETTINGS_EVIDENCE.md)、[缺口](../agent/vehicle-settings/VEHICLE_SETTINGS_ISSUES.md) | 按 confId 查阅目录、权限、读写、回执、已知限制 |
| [固件升级](ota.md) | BLE、Wi-Fi / Wi-Fi DVR 与 IoT 升级入口和验证边界 |
| [仪表皮肤](instrument-skin-completion-plan.md)、[仪表壁纸与皮肤分析](instrument-wallpaper-skin-analysis.md) | 本地工具链与云端目录的实现和待核实事务 |
| [AP 模式分析](../toupinNew-ap-connection-analysis.md) | 参考 APK 的连接行为及与本项目的区别 |

## 页面和数据流

- 「车辆」主页集中展示车况和车控快捷操作，扩展信息单列。「更多」提供诊断、车库、车辆设置、仪表、OTA 和账号。`MainNavigation` 定义路由，`MainScreen` 装配共享页面和平台业务入口。
- `BleVehicleStatusSource` 提供带 VIN 和来源的 TTP 观察。车辆主页由 `VehicleHomeStatusPolicy` 在当前 VIN 已连接时优先使用实时 TTP，并允许缺失值回退云端。断开时可显示最近云端上报，IoT 服务到期且离线时使用当前 VIN 的可用 TTP 缓存并停止云端回退。诊断中的实时故障和雷达依赖 BLE，云端最近上报单独显示。Android 小组件和主页共用锁状态解析。
- `VehicleProfileSource` 提供车辆资料。车身图优先取 `skinPicUrl`，回退 `imgUrl`。`VehicleCloudTheme` 按 VIN 缓存动态主题和用户云端背景，切车后立即使用当前 VIN 的缓存。云端应用主题由签名 POST `user/theme/queryUserApplyThemeAndVariedTheme` 读取，参数为 `cityCode/vin/modelNo/seriesCode`。用户背景只取 `userApplyThemeVo.themeImageVos` 中 `range1=1 && range2=2` 的 `pictureUrl`。`range1` 接受 2/3/1/5/4。`range2=0/1` 是未选中/选中图。
- 背景优先级为 `bannerVehicleBgImg` → `loveCarImgUrl` → 纯色。当前 VIN 的动态配置存在 `bannerVehicleBgImg` 时判定为定制款。`bikeGameThemeVOList.colorType` 的 1/2/3 分别对应金色莱卡恩、橙色邦布、粉色艾莲·乔。角色覆盖只保存在本机，可恢复「跟随云端」，浅深色使用各自图片，取色随最终背景 URL。
- 车辆设置由 `CarSettingsGateway` 读取 VIN 的 `bikeConfigVos`，由 `CarSettingsController` 负责条目、草稿、权限与回执。通用写入走 `CloudCarSettingWriter` 的 BLE / 云端分流，独立设置复用其 Controller 与 Gateway。`CloudCarSettingWriter`、`VehicleSettingCommands` 和 `VehicleSettingFrameEncoder` 的支持范围需逐项核实。
- 登录使用 `AuthController` 与 `YadeaAuthGateway`，登录态经 `AppPreferences` 与宿主的 `SecretStore` 管理。车联网期限使用 `iotExpireDays` 与 `iotCardExpireTime` 判断。天数小于 0 或已超出到期时间均为到期，仅有日期时有效至该日结束，无时区时按 UTC+8 解释。两项均无法判断时显示「未知」。天数小于 −90 时续费入口显示「查看服务」。

## OTA、仪表与导航投屏

- OTA 的共享页面使用 `OtaController` 与 `YadeaOtaGateway`。Android 宿主注入本地传输，云端任务决定升级方式与目标部件。各方式的实现入口与验证边界见 [固件升级](ota.md)。
- 本地仪表工具支持生成、校验、预览、导出与上传。原厂云端目录在 Android 提供浏览和下载校验，包应用与恢复默认的确认边界见仪表皮肤专题。
- 「连接 → 投屏」复用 `MirrorConnectFlow`、`MirrorEngine` 与帧源能力。手动建链和 BLE 唤醒后的自动 Wi-Fi 建链复用协商及传输。Android 导航包含地址、CarWith 与 CarLife+，后两者由车联帧源提供解码、手机预览和触控，Android 前台服务管理投屏生命周期，媒体音频按设备能力路由。平台支持情况以 `FrameSourceCapability` 为准。设备组件、音频、触控、息屏和实际仪表结果需按 ROM 与型号分别验证。
- `navigationReceiverSimulator` 是本地 JVM 接收端，使用 `.\gradlew.bat :navigationReceiverSimulator:run` 启动。模拟协商与接收可定位会话问题，真机表现需独立验证。

旧阶段实施计划可从 Git 历史追溯。未覆盖的第三方登录、推送、家庭共享和外设等仍是候选专题，范围与证据以对应任务为准。
