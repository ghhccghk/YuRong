# 仪表皮肤补全计划

日期：2026-11-21。范围是实体仪表的壁纸和皮肤，不是 App 外观主题。

## 资料与现状

- `instrument-wallpaper-skin-analysis.md` 记录 `toupinNew.apk` 的本地图片生成及 TCP 8880 上传链路；仓库已有对应的生成器、参考包、校验和传输会话。
- `InstrumentThemeScreen` 只有选图和“生成并设置”，没有实际资源帧预览；上传失败后需要重复生成，选图回调与任务取消的状态也没有完整隔离。
- 原厂资料 `YadeaHook/temp_smali/.../WallpaperSkinActivity.smali` 的 `queryHasData`、`WallpaperSkinListFragment.smali` 的 `v` 使用 `theme/queryAppPage`；列表点击通过 `RouterCenter.h1` 进入详情。这属于另一条云端资源链路，不能把目录图片 URL 直接当成当前本地皮肤包上传。
- `AUTONOMOUS_REPAIR_MATRIX.md` 的 `special:meter_wallpaper_skin` 仍是 PARTIAL。不能通过本地生成预览将其标记完成。

## 本轮实施

1. 将本地皮肤制作与上传分开：生成和校验完全离线，生成后才提供上传入口。
2. 从实际生成包读取 20 张 JPEG，提供大圈、小圈和逐帧预览；预览不伪造速度、车辆状态或仪表执行结果。
3. 在当前应用会话内保留生成包，上传失败或停止后可以直接重试；修改预设或所需图片时使旧包失效。退出应用后需要重新生成，界面明确说明。
4. 防止并发选图、迟到选图回调、取消后继续连接和后台生成覆盖新状态；生成器只读取当前预设需要的图片，并确保失败与取消时释放位图。
5. 保持现有壁纸及皮肤传输协议、包格式、姿态表和仪表确认语义；复用 App 语义控件兼容两套 UI。

## 后续云端阶段

1. 沿 `WallpaperSkinListFragment → RouterCenter.h1 → 详情页` 补齐 `ThemeWallEntity` 字段、分页/签名/权限，以及下载资源的真实包格式。
2. 对照原厂 smali 核实选择、下载、应用、恢复默认与结果回读；按 VIN 和资源事务隔离状态。
3. 只有上述契约完整后，才将云端授权的 `special:meter_wallpaper_skin` 动态入口连接到云端管理页面。不得新增猜测命令。

## 验证边界

本轮仅执行 shared JVM/JS/Wasm 编译、Android assembleDebug、Desktop build（跳过测试任务）及 diff 检查。不运行测试、登录、云端目录请求或真实仪表写入。界面运行检查和实车兼容性需分别记录，不能把构建通过当作实车验证。
