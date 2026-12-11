# 功能矩阵

按 2026-12-11 源码列出入口。平台能力以实际注入与运行时门控为准。需要复核时从矩阵中的入口沿状态流和调用链检查。

| 功能域 | 源码入口 | 当前实现与验证边界 |
| --- | --- | --- |
| 双主题、导航和设置 | `ui/MainNavigation.kt`、`ui/theme/UiTheme.kt`、`ui/components/`、`settings/AppPreferences.kt` | 一份页面、原生双主题、窄屏/宽屏导航及应用设置。视觉与持久化按平台验证 |
| BLE、Wi-Fi 和网络 | `ble/`、`wifi/`、`network/` | Android 有车辆 BLE。Android/JVM 有 HTTP 和 TCP/UDP。各平台见能力文档 |
| 云端车辆资料、状态和主题 | `vehicle/VehicleProfileGateway.kt`、`vehicle/VehicleCloudStatusGateway.kt`、`vehicle/VehicleCloudTheme.kt` | 资料和主题按 VIN 读取。首页在实时 TTP、云端上报及离线缓存间按条件选择 |
| 车控和 Android 小组件 | `vehicle/VehicleControl.kt`、`VehicleDashboardScreen`、`androidApp/.../widget/` | 主页和小组件共用锁状态规则，执行条件和状态读取各自验证 |
| 车辆设置 | `carsetting/`、`CarSettingsScreen` | 当前 VIN 云端目录、分项写入路由与状态确认。详细范围见设置矩阵 |
| 音效与仪表 | `CustomSoundGateway`、`SoundPreviewPlayer`、`instrumentskin/` | 音效云端管理与 Android 试听。本地仪表皮肤处理及 Android 云端下载校验。车辆端音效应用和云端皮肤安装有各自缺口 |
| 导航投屏 | `mirror/`、`MirrorScreen`、`NavigationProjectionService`、`navigationReceiverSimulator` | Android 具备 CarWith/CarLife+ 入口和能力检测。真实组件、触控、音频与仪表结果按设备组合核实 |
| 账号与 OTA | `auth/`、`ota/`、Android 宿主 | 支持认证会话和 OTA 平台装配。真实登录和升级执行需单独验证 |

- [共享 UI 指南](../ui/README.md)
- [车辆开发指南](../vehicle/README.md)
- [BLE 与平台传输](../vehicle/ble-platform-capabilities.md)
- [车辆设置矩阵](vehicle-settings/VEHICLE_SETTINGS_MATRIX.md)
- [工程审计](PROJECT_AUDIT.md)
