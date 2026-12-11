# BLE 与平台传输

以 2026-12-11 的源码为基线。`BleAdapter` 定义扫描、连接、服务发现、GATT 读写、订阅和断开。`BleCapabilities`、`BlePermissionState` 和 `BleErrors` 描述平台能力、权限和失败。车辆会话由 `VehicleConnectionCoordinator` 管理。Android 宿主注入适配器，`AppViewModel` 在生产流程显式提供 `VehicleTokenPairingStep`。

## 当前平台能力

| 平台 | 车辆 BLE | HTTP | TCP/UDP 与投屏 |
| --- | --- | --- | --- |
| Android | `AndroidBleAdapter` 支持扫描、连接与 GATT | `AndroidHttpTransport` | TCP/UDP 可用，Wi-Fi 连接与投屏由宿主、帧源和会话共同提供 |
| Desktop/JVM | `JvmBleAdapter` 明确为不支持 | `JvmHttpTransport` | TCP/UDP 可用。支持部分帧源，自动投屏依赖的平台能力另行检查 |
| iOS | `IosBleAdapter` 明确为不支持 | `UnavailableHttpTransport` | TCP/UDP 工厂报告不支持 |
| JS / WasmJS | `JsBleAdapter` / `WasmBleAdapter` 明确为不支持 | `UnavailableHttpTransport` | TCP/UDP 工厂报告不支持 |

四个非 Android BLE 实现均复用 `UnsupportedBleAdapter`。HTTP 请求体当前为字符串。网络传输实现、宿主注入及功能门控分别核对。先查 [连接状态机](connection.md) 与 [车辆开发指南](README.md)。

## 设备标识与会话就绪

- Android 的设备地址进入车辆绑定、最近设备和 P2P 匹配流程。移植平台实现时分开维护平台标识、可信 MAC 与 VIN，并保留已有 `vehicle_last_mac` 的类型和含义。CoreBluetooth identifier 和浏览器设备 ID 只用于平台选择和连接。需要车辆 MAC 的路径在缺少可信来源时明确不可用。
- 区分蓝牙开关与权限、GATT 链路与服务发现、车辆鉴权、初始化报告和业务可用性。`BleConnectionState.Ready` 表达 GATT 层状态。生产宿主显式注入车辆鉴权步骤。若新增宿主，核对鉴权与初始化依赖。
- 当前 `runInitialization` 在队列返回或捕获非取消异常后发布 `CONNECTED`。消费设备信息、车辆状态、OTA 与其他依赖时检查实际就绪条件。

## 后续验证

- Android 复查服务发现与其他 GATT 操作的串行边界、超时/取消后的连接清理、旧连接回调、可变通知载荷、缓冲溢出，以及 Activity 与前台服务的所有权。此前的两份本地审计基于 2026-10-21 的快照，细节以现有 `AndroidBleAdapter` 和目标设备行为为准。
- iOS 须验证 CoreBluetooth 授权、广播身份、后台和恢复。浏览器须验证用户手势、设备选择、权限、重连与不可用反馈，WasmJS 还需单独验证浏览器互操作。Desktop 的 WinRT、CoreBluetooth 和 BlueZ 桥接属于待验证路线。
- 设备验收分别记录扫描与权限、连接与重连、服务发现与通知、MTU、初始化与前后台切换。OTA 执行及回执关联需要单独证据和验证。Windows、macOS、Linux 与各目标浏览器分别记录环境和结果。
- 2026-10-21 本地实施记录报告非 Android 骨架修复后共享目标编译、Android Debug 构建及 `UnsupportedBleAdapterTest` 通过。全量 JVM 验证另有三项历史失败，涉及 `WifiOtaProtocolTest`、`YadeaOtaGatewayTest` 和 `VehicleDiagnosticsTest`。该次未完成 Android 真机和其他平台的真实 BLE 验证。当前整理仅做文档检查，验证规则见 [AGENTS.md](../../AGENTS.md)。
