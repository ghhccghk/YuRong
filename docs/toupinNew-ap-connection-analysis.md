# toupinNew.apk AP 模式连接逻辑分析

分析对象为仓库根目录中的 `toupinNew.apk`，不是当前项目构建产物或同目录的 `yadea.apk`。本文依据随仓库存在的 `jadx-toupinNew/sources` 反编译结果进行静态分析，主要涉及 `com.example.bleconnectse.YadeaOtaClient`。未运行 APK，也未连接车辆验证。

## 结论概览

AP 模式是手机加入仪表创建的 Wi-Fi 热点后，通过热点局域网与车辆服务通信。应用有两类连接入口：扫描 `YD…ICM` 热点并匹配当前 BLE 车辆，或依据 BLE MAC 直接生成 SSID/密码并请求连接。Android 10 及以上通过 `WifiNetworkSpecifier` 请求系统连接，连接后保留 Android `Network` 对象，并用它创建 TCP Socket、绑定 UDP DatagramSocket。

AP 目标地址默认为 `192.168.7.1`。Wi-Fi 请求成功只说明系统提供了该网络，不能单独证明车辆 TCP 服务或应用层协议已就绪。

## 总体时序

```mermaid
sequenceDiagram
    participant UI as 主界面
    participant C as YadeaOtaClient
    participant OS as Android Wi-Fi/Connectivity
    participant Bike as 仪表 AP
    UI->>C: connectAp(BLE MAC)
    C->>C: BLE MAC 派生 SSID/密码
    C->>OS: startScan()
    OS-->>C: SCAN_RESULTS
    C->>C: 过滤 YD…ICM 并匹配 BLE 锁定目标
    C->>OS: requestNetwork(WifiNetworkSpecifier)
    OS->>Bike: 关联目标 SSID/BSSID
    OS-->>C: onAvailable(Network)
    C->>C: 保存 Network、探测本机 IPv4、标记 AP 就绪
    Note over C,Bike: 后续 OTA/投屏使用该 Network 绑定套接字
```

## 连接状态与入口

`MainActivity` 的 AP 按钮将候选面板切换为 AP 并调用 `connectAp(null)`。`connectAp()` 并不立刻提交 Android Wi-Fi 连接请求，它先扫描热点。若已有有效 BLE 锁定地址，则扫描时标记自动连接锁定目标；否则扫描结果进入 AP 候选列表，由用户选择。候选项点击调用 `connectApProfile(profile, true)`，其中 `true` 表示手动覆盖锁定目标。

另有 `connectLockedApDirect(bleAddress)` 入口，它跳过扫描，直接用传入地址或当前已锁定的 BLE 地址构造 Wi-Fi 信息并连接。它会先标记锁定 AP 已发现。若没有有效 BLE MAC，则标记失败并结束。

`updateBleConnectionAddress()` 会在 BLE 地址有效时缓存规范化后的地址、生成 Wi-Fi profile，并清空旧 AP/P2P 候选和连接状态；BLE 地址无效或断开时会清理锁定目标和 AP 状态，避免沿用上一辆车的热点身份。

## BLE MAC 到 Wi-Fi profile 的派生

`buildWifiProfile()` 需要六段冒号分隔的 BLE MAC，并逐段按十六进制解析：

1. BLE MAC 转为大写。
2. 复制六个字节，将第 2 个字节（零基索引 1）加 `0x82`，按 8 位溢出取值，形成 Wi-Fi MAC。
3. 取 BLE MAC 的最后四个字节拼接为 SSID 后缀，构造 `YD{后四字节}ICM`。
4. 密码构造为 `Yadea@{Wi-Fi MAC}`。

例如 BLE MAC 为 `AA:01:02:03:04:05` 时，按源码推导出的 Wi-Fi MAC 为 `AA:83:02:03:04:05`，SSID 为 `YD02030405ICM`，密码为 `Yadea@AA:83:02:03:04:05`。这是对代码算法的示例，不代表某辆实际车辆的 MAC。

扫描模式会从系统扫描结果重建候选 profile。它要求 SSID 长度至少为 5、以 `YD` 开头且以 `ICM` 结尾，同时要求 BSSID 有效且不是 Android 隐私占位值 `02:00:00:00:00:00`。候选密码不是直接采用 BLE 派生函数，而是从 SSID 的 `ICM` 前两位和 BSSID 部分字节拼成密码 MAC；密码同样使用 `Yadea@` 前缀。结果按 BSSID 去重并按 RSSI 从强到弱排序。

普通扫描连接时，若存在 BLE 锁定 profile，候选需通过 SSID 或 MAC 匹配。匹配后实际连接参数会替换为 BLE 锁定 profile 的 SSID 和密码，扫描结果提供的 BSSID/RSSI 不保留。手动覆盖模式则允许选择其他扫描候选。

## 扫描与自动匹配

`scanApCandidates()` 的流程如下：

1. Android 10 以下不扫描，设置 AP 模式和目标 IP `192.168.7.1`，提示用户手动连接。
2. 检查 Wi-Fi/定位权限和手机 Wi-Fi 开关。
3. 注册 `android.net.wifi.SCAN_RESULTS` 广播接收器，清空旧候选并调用 `WifiManager.startScan()`。
4. 扫描启动失败时尝试读取现有扫描结果。
5. 扫描请求后 12 秒，如果尚未发现锁定 AP，则提示用户确认仪表 AP 已开启。

扫描结果只接受 `YD…ICM` 格式热点。没有锁定 BLE 目标时，应用展示一个或多个候选供用户选择；有锁定目标时，仅匹配对应热点并开始连接。新鲜扫描结果没有匹配目标时，日志提示继续等待。

## Android Wi-Fi 请求与回调

`requestApNetwork(profile)` 首先取消客户端之前持有的 Wi-Fi `NetworkCallback`，然后设置模式为 AP、目标地址为 `192.168.7.1`。它创建 `WifiNetworkSpecifier`，指定 SSID、WPA2 passphrase，若 profile 有 BSSID 则尝试附加 BSSID 限定。之后创建仅要求 Wi-Fi transport、移除 `NET_CAPABILITY_INTERNET` 的 `NetworkRequest`，并通过 `ConnectivityManager.requestNetwork(..., 30000)` 发起最长 30 秒的请求。

移除 INTERNET capability 表示该请求针对局域网热点，不要求热点提供互联网能力。成功连接时，`onAvailable(network)` 保存返回的 `Network`，以该网络探测通往 `192.168.7.1` 时使用的本机 IPv4，然后切回主线程更新状态：AP 就绪、清除请求中/失败状态、保存本机 IP。

失败与断开处理如下：

| 回调/情况 | 状态处理 |
| --- | --- |
| `onUnavailable()` | 清除 AP 就绪和请求中状态，标记连接失败，记录失败或取消。 |
| `onLost(network)` | 记录 AP 断开；只有丢失的网络仍是当前保存的 `wifiNetwork` 时，才清除该网络并将 AP 标记为未就绪。 |
| `requestNetwork()` 抛出 `SecurityException` | 清除请求中状态，标记失败并记录异常消息。 |
| 主动重新请求/断开 | 尝试注销旧 callback，清空 `wifiNetwork`，清除 AP 就绪和请求中状态。 |

`hasWifiPermission()` 检查 `ACCESS_FINE_LOCATION`，并在 Android 13（API 33）及以上额外检查 `NEARBY_WIFI_DEVICES`。扫描和连接入口也检查手机 Wi-Fi 已开启。Android 10 以下要求用户在系统设置中手动连接。该分支设置了 AP 模式和目标 IP，但不会建立本应用持有的 `wifiNetwork` callback。

## 套接字路由与本机地址

AP 连接成功后，`createSocket()` 优先使用 `wifiNetwork.getSocketFactory()` 创建 TCP Socket；`createDatagramSocket()` 创建 UDP DatagramSocket 后调用 `wifiNetwork.bindSocket()`。因此 AP 模式下业务套接字固定走被请求的热点网络，即使手机同时存在默认互联网网络。

本机 IPv4 探测顺序为：

1. 创建 DatagramSocket，并在可用时绑定 AP `Network`。
2. 将 UDP socket 的目的地址设为目标 IP 的 80 端口，通过本机路由选择获得本地地址。
3. 失败时枚举网络接口，查找 `192.168.7.*` 或 `192.168.49.*` 地址。
4. 仍失败时回退为 `192.168.7.2`。

OTA 请求帧中的本机地址只写入最后一个 IPv4 段，探测失败时回退段值为 `2`。

## AP 模式下的业务通信

### OTA

`startApOta()` 设置活动模式为 AP 并调用 `startOta()`。后台流程在手机 `0.0.0.0:8080` 启动 HTTP 固件服务，路径为 `/icm/upgrade`；随后向 `192.168.7.1:8888` 发送 TCP 请求。请求帧固定开头为 `59 44 F0 02 83`，本机 IPv4 最后一段放在后续字段，校验字节为 command/type/value 等相关字节求和低 8 位。

应用等待完整响应 `59 44 F8 00 F8 4B 4A`，最长等待 15 秒。收到后认为车辆将通过 HTTP 拉取升级包；HTTP 服务收到 `finish=1` 时记录文件拉取完成。TCP Socket 使用 AP 的 `Network` SocketFactory。

### 投屏、壁纸与仪表皮肤

AP 是投屏、壁纸和仪表皮肤功能可选的网络模式，目标仪表地址为 `192.168.7.1`。源码可确认连接成功后这些功能保存或使用 `wifiNetwork`，并通过 AP 网络进行 TCP/UDP 通信。壁纸和皮肤入口会检查 `isApReady`，未收到系统 `onAvailable` 时拒绝开始。普通导航投屏的完整协程在 jadx 输出中被标记为无法反编译，因此本文不据该段推断其完整帧交互或命令序列。

## 状态语义与分析边界

- `isApConnectionRequested` 表示已发起系统网络请求且尚未完成。
- `isApReady` 在 `onAvailable` 回调中置真，表示 Android 已提供请求的网络。
- `isApConnectionFailed` 表示请求失败、不可用或直接连接前置条件不满足。
- `activeMode` 表示后续业务选择使用 AP 还是 P2P。
- `wifiNetwork` 是后续 AP 流量绑定的 Android 网络句柄。

这些变量不是车辆应用层握手状态。除 OTA 外，本次静态分析未确认一个通用的 AP 探活握手。未实际连接车辆，无法验证不同仪表固件的热点开放时机、派生密码是否覆盖所有车型、系统弹窗交互与重连行为。

## 关键源码索引

| 内容 | 反编译文件与方法 |
| --- | --- |
| 主界面 AP 入口 | `jadx-toupinNew/sources/com/example/bleconnectse/MainActivity.java`，`connectAp(null)` 调用 |
| BLE 地址更新与连接入口 | `YadeaOtaClient.java`，`updateBleConnectionAddress()`、`connectAp()`、`connectLockedApDirect()` |
| profile 派生 | `YadeaOtaClient.java`，`buildWifiProfile()` |
| 扫描与请求连接 | `YadeaOtaClient.java`，`scanApCandidates()`、`handleApScanResults()`、`requestApNetwork()` |
| 热点扫描结果转 profile | `YadeaOtaClient.java`，`scanResultToWifiProfile()`、`passwordMacFromAp()` |
| Android 网络回调 | `YadeaOtaClient$requestApNetwork$1.java` |
| TCP/UDP 网络绑定 | `YadeaOtaClient.java`，`createSocket()`、`createDatagramSocket()` |
| OTA 请求与 HTTP 服务 | `YadeaOtaClient.java`，`startOta()`、`startHttpServer()`、`sendTcpOtaRequest()`；`OtaHttpServer.java` |
| 手动候选选择入口 | `MainActivityKt.java`，`CandidateListPanel` 中的 `connectApProfile(profile, true)` |
