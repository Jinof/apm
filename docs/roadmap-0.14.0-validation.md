# Roadmap 0.14.0 API 配置优化

Android APM 0.14.0（构建 31），2026-12-12。使用方法见 [API 设置](README.md#android)，地址选择和权限边界见 [外部 API 契约](external-apis.md#按-wi-fi-选择地址)。

## 地址选择

在 Android 15 只读模拟器上连接虚拟 Wi-Fi `AndroidWifi`。Base URL 和内网地址分别指向两个端口不同的本机 HTTP 测试服务，便于核对实际收到请求的一端。测试使用临时密钥、生成的图片和模拟响应，未接入用户的模型服务。

| 条件 | 新任务使用的地址 |
|---|---|
| 连接 `AndroidWifi`，填入 `AndroidWifi`，已授权且系统定位已开启 | [内网地址](assets/roadmap-0.14.0/wifi-connected.png) |
| 连接 `AndroidWifi`，填入 `androidwifi` | [Base URL，名称大小写不匹配](assets/roadmap-0.14.0/wifi-mismatch.png) |
| 未授权精确位置 | [Base URL，显示授权入口](assets/roadmap-0.14.0/wifi-denied.png) |
| 系统定位关闭 | Base URL |
| 断开 Wi-Fi | Base URL |

每种情况下，点击「获取模型列表」后选中的服务收到两次分页 GET。点击「测试连接」，第一次返回 HTTP 401，第二次手动测试成功。另一服务始终收到零次请求。模型列表只写入实际请求地址对应的加密缓存。保存后回读的 Base URL、模型、密钥、协议和 Wi-Fi 规则与草稿相符。

另用空白配置检查授权流程。进入编辑器和填写两个地址时没有弹出系统授权框。点击「授权读取 Wi-Fi 名称」后，在系统弹窗选择精确位置和仅使用应用期间允许。回到编辑器后，提示从「未授权读取 Wi-Fi 名称，当前使用 Base URL」变成「Wi-Fi 名称匹配，当前使用内网地址」，草稿未丢失。

## 任务中途切网

1. 模拟器连接 `AndroidWifi`，标注并发度与合并张数均设为 1，启动两张照片的所选标注。内网测试服务先暂缓回复第一张。
2. 在设置列表打开期间断开模拟器 Wi-Fi，列表中的地址随即变回 Base URL。让第一张返回，第二张仍发往原内网服务，两张照片各写入一条标注。
3. 提交新的 Agent 搜索，Base URL 收到一条搜索规划请求。重新连接 Wi-Fi 后下一次地址选择恢复为内网。整个过程不改写已保存的默认地址或启用项。

## 构建与验证

`make check` 使用 Android Studio JBR、Gradle 离线依赖和全新隔离目录。Promise 格式、lint 和结构检查通过，Python 32 项、JVM 66 项通过。Android lint 为 0 错误、3 条既有警告，涉及旧偏好同步清理、备份声明与启动页背景。主包和测试包均通过 API-only 检查。

JVM 测试覆盖 Android 返回的引号、名称大小写和空格、未知名称、无效地址、传输许可与配置快照。模拟器测试入口为 `ApiConnectionSettingsTest`、`SettingsStoreTest` 和 `ApiAnnotationWorkflowTest`。地址测试用 `apmWifiState` 指明模拟器当前状态，切网测试同时要求 `apmApiWorkflowEmulator=true`、`apmWifiSwitch=true` 和模拟器硬件标识。

Android 15 模拟器通过 83 项回归，包括匹配网络上的请求验证、断网期间的标注与搜索、编辑器旋转和清空规则、加密配置兼容与缓存隔离。另外单独通过上述四种 Base URL 场景和跨进程重启的写入、核验两阶段。未运行需要外部样图的演示数据导入。

## APK 与真机

隔离验收包 `/private/tmp/apm-0140-XXh54G8q/verified/outputs/apk/debug/app-debug.apk` 和交付包 `android/APM-0.0.2-debug.apk` 逐字节一致。包名为 `com.jinof.apm`，签名证书与构建 29 和 30 相同。APK SHA-256 为 `13dffd5515992bdbba15509c32717964673b4c577c117e06ea04835d56ac6893`。

已在 23127PN0CC 上用 `adb install -r` 将现有 0.12.0（构建 29）升级到 0.14.0（构建 31）。回读的已安装 APK 与交付包哈希一致。升级前后 Android 用户、首次安装时间、相册数据库、WAL 和加密 API 配置文件的标识、大小及 SHA-256 均保持不变。真机未授予位置权限，未改写原配置。切网和 API 请求验收在模拟器上完成。
