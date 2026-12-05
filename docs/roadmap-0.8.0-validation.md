# Roadmap 0.8.0 · 相册页头、标注绿点与 Agent 设置

Android APM 0.8.0（构建 24），2026-12-05。

## 相册

第一行左对齐显示全册可访问的照片总数。第二行取所有已知拍摄时间中的最早和最晚值，转换成设备本地日期，按首尾包含的自然日计算跨度。模拟器中的七张测试照片显示为「7 张照片」和「从 2026-10-13 - 2026-10-15 共 3 天」。从热力图筛选后，页头仍显示全册统计，筛选范围和数量单独显示在下方。[相册截图](assets/roadmap-0.8.0/album.png)

同一天拍摄的照片跨度为 1 天，中间没有拍摄的日期也计入跨度。缺少拍摄日期的照片计入总数，日期范围取其余有日期的照片。空相册显示「暂无拍摄日期」，照片全部缺少日期时显示「拍摄时间未记录」。回归覆盖跨午夜及夏令时切换，页头滚出后仍显示首个可见缩略图的拍摄日期。[日期测试](../android/app/src/test/java/com/jinof/apm/PhotoWallModelsTest.kt) · [相册布局测试](../android/app/src/androidTest/java/com/jinof/apm/AlbumScrollTest.kt)

相册、本地搜索和 Agent 搜索结果共用缩略图标记。有已保存标注时，右下角显示带细白边的实心绿点。点绿点打开对应标注详情，点照片其他区域打开原图。标注进行中显示进度圈。测试检查了绿点的实心像素、位置、无障碍名称和两种点击结果。[绿点与点击测试](../android/app/src/androidTest/java/com/jinof/apm/PhotoAnnotationBadgeTest.kt)

## Agent 和设置

底栏有相册、热力图、Agent 三项。点 Agent 标题行右侧的「设置」进入 API 设置，底栏仍选中 Agent。编辑页先返回 API 列表，有未保存修改时会提示确认。从设置列表返回 Agent 首页，再按系统返回回到相册。[Agent 截图](assets/roadmap-0.8.0/agent.png) · [设置截图](assets/roadmap-0.8.0/settings.png)

旧设置入口和配置无效时的引导也进入 Agent 内的设置。模拟器实际点按验证了右侧入口、系统返回，以及缺少 API 配置时从「开始全量标注」跳转至设置。切页和旋转后的编辑草稿、连接测试和配置保存也通过回归。三页之间全部六个有向点按、四个相邻横滑方向均已到达目标页。[导航测试](../android/app/src/androidTest/java/com/jinof/apm/PhotoWallHeatmapActivityTest.kt) · [设置测试](../android/app/src/androidTest/java/com/jinof/apm/ApiConnectionSettingsTest.kt)

## 构建与交付

Promise 校验、59 项 Android JVM 测试、66 项 Android 15 模拟器仪器测试、两次选择会话跨进程探针和 23 项 Python 测试通过。Android lint 为 0 个错误、7 条警告。主 APK 和测试 APK 均通过 API-only 检查。

交付文件为 `android/APM-0.0.2-debug.apk`，与隔离验收包 `/private/tmp/apm-080-ui-2YrJlBAr/build-3/outputs/apk/debug/app-debug.apk` 的 SHA-256 均为 `384b03b1b0324d8f397931e46b9e40869f4b7ecdcb917ed053b41bab06c005a8`。

2026-12-05，真机 `23127PN0CC` 通过 `adb install -r` 从 0.7.0（构建 23）更新到 0.8.0（构建 24）。手机上已安装 APK 的 SHA-256 与交付包一致。更新前后首次安装时间相同，私有数据库和 WAL 的文件标识、大小及 SHA-256 均一致。
