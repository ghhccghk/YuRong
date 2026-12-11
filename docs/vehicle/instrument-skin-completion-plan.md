# 仪表皮肤补全计划

日期：2026-11-21。范围是实体仪表的壁纸和皮肤，不是 App 外观主题。

## 资料与现状

- `instrument-wallpaper-skin-analysis.md` 记录 `toupinNew.apk` 的本地图片生成及 TCP 8880 上传链路；仓库已有对应的生成器、参考包、校验和传输会话。
- `InstrumentThemeScreen` 只有选图和“生成并设置”，没有实际资源帧预览；上传失败后需要重复生成，选图回调与任务取消的状态也没有完整隔离。
- 原厂资料 `YadeaHook/temp_smali/.../WallpaperSkinActivity.smali` 的 `queryHasData`、`WallpaperSkinListFragment.smali` 的 `v` 使用 `theme/queryAppPage`；列表点击通过 `RouterCenter.h1` 进入详情。这属于另一条云端资源链路，不能把目录图片 URL 直接当成当前本地皮肤包上传。
- [车辆设置矩阵](../agent/vehicle-settings/VEHICLE_SETTINGS_MATRIX.md) 的 `special:meter_wallpaper_skin` 仍为 PARTIAL。原厂目录下载和校验已有入口，应用与恢复默认仍待核实。

## 本轮实施

1. 将本地皮肤制作与上传分开：生成和校验完全离线，生成后才提供上传入口。
2. 从实际生成包读取 20 张 JPEG，提供大圈、小圈和逐帧预览；预览不伪造速度、车辆状态或仪表执行结果。
3. 在当前应用会话内保留生成包，上传失败或停止后可以直接重试；修改预设或所需图片时使旧包失效。退出应用后需要重新生成，界面明确说明。
4. 防止并发选图、迟到选图回调、取消后继续连接和后台生成覆盖新状态；生成器只读取当前预设需要的图片，并确保失败与取消时释放位图。
5. 保持现有壁纸及皮肤传输协议、包格式、姿态表和仪表确认语义；复用 App 语义控件兼容两套 UI。

## 2026-11-22 进展

- 本地选图改为整行操作：导入或更换小圈图、背景图和壁纸图。Android/Desktop 复用既有系统选图器。生成、预览和上传仍各自独立。
- 云端目录已接入已有 Android 车辆设置网关。仅在已登录、车型明确、当前 VIN 的云端配置下发 `special:meter_wallpaper_skin` 时可打开。无写权限时也只允许浏览。关闭页面、切换车辆或账号后丢弃目录状态，不在本地仪表页预先请求。
- `WallpaperSkinListFragment.v → d32.s → s4.p` 证实 `theme/queryAppPage` 是 GET；`f84.a` 加 `_gateway=True`，`le` / `tb0` 用签名参数替换业务查询参数。请求含 `vin`、`modelNo`、`type`（壁纸 1、皮肤 2）、`size=10`、`current`（从 1 开始）、`experimental=1`，均为字符串。响应由 `CommonPageBean.records`、`hasNext` 驱动分页，`ThemeWallEntity.surfaceUrl` 和 `detailUrlList` 只用于预览。

## 本地逐帧扩展

- `jadx-toupinNew` 的 `InstrumentSkinPreset` 仅定义「换小圈」「换背景」「小圈+背景」。保留三种预设，新增本项目独有的「仅逐帧」。
- 任意预设都可按资源名覆盖 20 帧中的一帧或多帧。覆盖图整帧以 800×480 居中裁切，透明部分铺黑；未覆盖的帧从预设生成，「仅逐帧」则保留参考 JPEG。
- 更改或移除覆盖后使旧生成包失效；预览继续读取实际打包的 JPEG。沿用 332496 字节上限、质量阶梯、资源顺序和 CRC 校验，不修改车辆传输协议。
- 原版在连接仪表前将生成包写入应用目录的 `skins/generated_SKINPACKRES`。当前 Android/Desktop 提供显式「导出皮肤包」，由用户选择保存位置，导出与预览和上传使用同一份校验后的字节。取消不清空当前生成包。

## 云端下载阶段

- Android 云端详情页提供「下载并校验」。只对带合法 HTTPS `resourceUrl` 和 32 位十六进制 `downloadHash` 的记录开放；不使用封面和详情图，也不向资源服务器附带账号凭证。
- 原版 `WallpaperUploadActivity.downloadFile → WallpaperViewModel.M` 清理资源地址中包裹的反引号，`WallpaperViewModel.W0/a1` 计算并比较文件 MD5。实现沿用此校验，将 16 MiB、60 秒作为客户端保护上限，不猜测 `packageSize` 和 `downloadOverTime` 的单位。
- 下载支持取消和重试。账号、VIN、资源详情发生变化时撤销旧请求；通过校验的字节仅保留在当前详情中，不落盘。MD5 匹配仅代表与目录记录一致，不代表包适配仪表或应用成功。

## 后续云端阶段

1. **应用与回执。** `WallpaperSettingManager.D` 按不同阶段调用 `WifiSkinConnectHelper` 和 `WallPaperSendManager.s/o/n`。仍需用真实资源样本或等效静态证据确认下载文件结构和分支兼容性，核对 BLE/开机/P 档、仪表身份及最终应用回执，不能把下载文件直接送进本地 800×480 皮肤协议。
2. **恢复默认。** `WallpaperSkinActivity$setWallpaperSkinDefault$1` 构造参数为 0 的 `CommandBean`，`qg` 用 BLE 命令映射壁纸 `0x142`、皮肤 `0x143`；这是命令表 ID，不是可直接发送的帧。`WallpaperSkinActivity$a.onNotifyDataCallBack` 在等待操作期间观察对应的 `customWallpaperFeedback/customSkinFeedback` 为 0，另有 5 秒超时。接入前仍需确认打包参数和目标连接，并区分设置后新收到的有效 TTP 数据、缺失字段补零和早已处于默认值，不能把任意收到的 0 当作成功。

## 验证边界

本轮仅执行 shared JVM/JS/Wasm 编译、Android assembleDebug、Desktop build（跳过测试任务）及 diff 检查。不运行测试、登录、云端目录请求或真实仪表写入。界面运行检查和实车兼容性需分别记录，不能把构建通过当作实车验证。
