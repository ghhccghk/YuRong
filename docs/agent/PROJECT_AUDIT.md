# 工程审计与维护边界

基线为 2026-12-11 的静态源码核对。模块、构建命令和协作规范见 [README.md](../../README.md) 与 [AGENTS.md](../../AGENTS.md)。功能入口及平台限制见 [功能矩阵](FEATURE_MATRIX.md)。

## 设置与会话

- `AppPreferenceKeys` 集中定义持久化字段。Android 使用 `SharedPreferencesPreferenceStore`，Desktop 使用 `JavaPreferencesStore`，JS/WasmJS 使用 `LocalStoragePreferenceStore`，iOS 使用 `NSUserDefaultsPreferenceStore`。缺失键返回声明默认值，iOS 需先判断键是否存在再读取标量。参见历史项 `IOS-PREF-001`。
- 未来 schema 阻止 `AppPreferences.writeTyped` 覆盖配置。认证写入经单独的 schema 检查。Android 宿主使用 `AndroidSecretStore`，成功迁移 token 后清除旧普通偏好值。退出或换绑后检查 `PreferenceWriteResult`，本地更新失败时重读实际状态并提示。参见 `SETTINGS-FUTURE-SCHEMA-005` 与 `AUTH-CONTACT-CLEAR-006`。
- 历史项 `PREF-OBSERVE-002` 的静态检查未定位用户可见的陈旧状态。后续以具体键、后端和复现调用链为依据。
- 紧急联系人保存保留经验证的请求值，并校验号码格式、重复号码、姓名长度和字符。车主手机号可按现有规则回退当前登录用户。车辆设置中的联系人和 SOS 再按 VIN、目录及联系人完整性门控。详见 [设置证据](vehicle-settings/VEHICLE_SETTINGS_EVIDENCE.md)。

## 平台支持与验证

- `MIRROR-SOURCE-GATE-003` 的能力门控已接入投屏入口。`NETWORK-PLATFORM-004` 涉及 iOS/JS/WasmJS 的 TCP/UDP 工厂和错误反馈。Android 与 JVM 已有独立实现，其他平台的接入与错误收尾仍须分别验证。详见 [BLE 与平台传输](../vehicle/ble-platform-capabilities.md)。
- 排查时先确认数据来源、源码调用路径和平台注入，再分别记录静态、离线测试、构建和设备结果。仅编译测试源码时标为编译。设备、账号和车辆环境按 [AGENTS.md](../../AGENTS.md) 的约定使用。
- 2026-11-07 的通用修复队列、报告及验证记录可从 Git 的 `9c39c0f:docs/agent/REPAIR_REPORT.md` 追溯。同轮队列和历史位于该提交的 `docs/agent/`。
