# 固件升级

OTA 由 `OtaScreen`、`OtaController` 与 `YadeaOtaGateway` 协作。Android 宿主注入 BLE 适配器和 Wi-Fi 安装器。任务中的升级方式和部件决定实际分支，页面支持查询任务、当前固件、云端进度及按 VIN 分页的升级记录。

| 方式 | 代码入口 | 结果边界 |
| --- | --- | --- |
| BLE | `BleOtaInstaller` | 下载与解析固件、通过云端确认，再在当前 BLE 会话发送。传输阶段的通知与最终升级结果分别核对 |
| Wi-Fi / Wi-Fi DVR | `WifiOtaInstaller`、`WifiOtaProtocol`、`WifiOtaFileServer` | 通过目标 P2P 网络连接仪表，完成鉴权后由本地文件服务提供固件。下载结束与目标部件升级结果分别核对 |
| IoT | `OtaController`、`YadeaOtaGateway` | 通过云端提交确认并观察任务。任务接受与车辆最终执行分别记录 |

原厂接口与 Wi-Fi 报文证据可在 Git 的 `d637291:docs/实现方案/remaining-features-plan.md` 中查阅。实现变更时按 [协作规范](../../AGENTS.md) 核对分包、回执、超时、取消和会话归属。实车验证按升级方式、车型及部件单独记录。
