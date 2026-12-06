# Roadmap 0.10.0 · Provider 设置与图片连接测试

Android APM 0.10.0（构建 26），2026-12-05。

## 使用

在 Agent 页点「设置」，新增或编辑 Provider。卡片内依次为名称、Base URL、API Key、协议双选开关、获取模型列表、模型选择和测试连接。新建时默认选中左侧的 OpenAI Responses。升级前已保存的 Chat Completions 配置继续使用原接口，编辑时可主动改用新的协议。

点「获取模型列表」后，从返回的模型中选择一个。重开编辑器，可以点模型栏右侧的箭头再次选择。获取成功会立即保存目录，当前模型以及其他草稿字段由「保存 API 设置」保存。「启用」决定后续标注或 Agent 搜索使用哪个 Provider。

## 接口验证

使用 Android 15 模拟器和本机可控的 HTTP 服务核对实际请求。

| 操作 | 验证内容 |
|---|---|
| 获取模型列表 | 根地址及带 `/v1` 的地址都保留代理前缀，并请求 `GET /v1/models`。首次请求无需先填模型，无照片或搜索文字。 |
| 翻页和持久化 | Anthropic 的两页目录返回重复项时按首次出现的顺序去重。获取结束后，另一个 SettingsStore 实例可立即读到完整列表，尚未保存的草稿未启用。 |
| 重新打开或刷新失败 | 从列表选择模型后保存，重新打开编辑器可离线选取。服务返回 401 后，上次列表与已选模型仍可读取。修改协议、地址或密钥后单独查找对应的模型目录。 |
| 图片测试 | 使用草稿与生成的 64×64 JPEG。Responses 发送到 `/v1/responses`，图片为 `input_image`。Messages 发送到 `/v1/messages`，图片为带 `image/jpeg` 的 base64 数据块。即使标注合并张数设为 8，测试也只发送一张图。 |
| 标注与搜索 | 搜索请求只含文本。合图的输出上限按实际照片数计算。拒绝、截断或结构错误会报错。同模型、同提示词版本的标注按实际协议记录和判重，升级前的标注仍可读取。 |

客户端、界面和数据库的回归用例见 [协议测试](../android/app/src/test/java/com/jinof/apm/ExternalApiClientTest.kt)、[设置工作流](../android/app/src/androidTest/java/com/jinof/apm/ApiConnectionSettingsTest.kt) 和 [标注来源测试](../android/app/src/androidTest/java/com/jinof/apm/ApmDatabaseTest.kt)。[Provider 配置卡片](assets/roadmap-0.10.0/provider-card.png) · [模型选择器](assets/roadmap-0.10.0/provider-models.png)

## 构建与设备

Promise 格式、lint 和结构检查通过。61 项 Android JVM 测试、72 项 Android 15 模拟器回归和 23 项 Python 测试通过。模拟器另行通过跨进程重启的准备、验证两个阶段。Android lint 为 0 个错误、7 条既有警告。主 APK 与测试 APK 都通过 API-only 检查。

中间一轮回归中，相册搜索旋转后曾读到上一条草稿。最终完整回归通过后，同一用例单独连续复测三次，三次均通过。

交付文件为 `android/APM-0.0.2-debug.apk`，2026-12-05 验收时的隔离构建输出为 `/private/tmp/apm-0100-provider-Q3a4njC4/build-5/outputs/apk/debug/app-debug.apk`。两者的 SHA-256 均为 `40ed6ad1bd9f8c19dd5f45f510cd74e884e05e0bdd0e81002aa4ed91dd7269ee`。签名证书与上一交付包一致。

2026-12-06，真机 23127PN0CC 通过 `adb install -r` 将 `com.jinof.apm` 从 0.9.0（构建 25）升级到 0.10.0（构建 26）。从手机回读的 APK 与交付包的 SHA-256 一致。升级前后首次安装时间相同，相册数据库、WAL 和加密 API 设置文件的文件标识、大小及 SHA-256 均一致。
