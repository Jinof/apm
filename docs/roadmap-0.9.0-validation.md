# Roadmap 0.9.0 · 相册统一搜索

Android APM 0.9.0（构建 25），2026-12-05。

## 使用方式

点相册右侧的放大镜打开「搜索照片」。标题右侧的「Agent 搜索」默认关闭。直接提交关键词会查本地标注，点推荐词或「全部标签」中的标签也可搜索。打开开关后，在同一输入框用自然语言描述照片，再点放大镜或键盘搜索键提交。两种模式共用结果列表，点照片打开原图，点右下角绿点查看已保存的标注。

切换模式保留输入文字，清除此前的结果、进度和错误。打开面板、编辑文字、切换开关和旋转屏幕均不会发起 API 请求。Agent 只把搜索文字和规划指令发给当前获准使用的 API。计划返回后，在本机用 1 到 4 个词按交集或并集查找可访问的照片。Agent 页保留选图、标注、任务进度和设置。

## 模拟器验收

Android 15 模拟器使用两张生成的测试照片。两张都有「木栈道」标签，其中一张还有「芦苇」。测试通过正常相册入口提交请求，并记录模拟 API 收到的消息。

| 操作 | 观察结果 |
|---|---|
| 本地搜索「木栈道」 | 得到两张照片，API 请求数为零。[关键词搜索截图](assets/roadmap-0.9.0/album-keyword-search.png) |
| 开启 Agent，输入「周末去哪儿散步」并旋转屏幕 | 开关与草稿保留，仍未发送请求。 |
| 提交后由测试 API 给出「木栈道」「芦苇」并要求同时满足 | 最终命中一张。请求包含当前模型和文本规划指令，未包含照片、媒体地址或已有标注。[Agent 搜索截图](assets/roadmap-0.9.0/album-agent-search.png) |
| 撤销传输许可，或 API 返回鉴权失败，再重试 | 未许可时请求被本机拦截。鉴权失败显示在相册内，再次提交成功后错误消失。 |
| 从结果打开原图，期间给另一张测试照片补上「芦苇」标签，返回相册 | 本地重跑已取得的计划，匹配照片增至两张，API 请求数不增加。 |
| 在 Agent 请求尚未返回时关闭开关并提交关键词 | 关键词结果立即出现，随后释放的旧响应未覆盖列表。 |

交互、请求内容和取消测试见 [相册工作流测试](../android/app/src/androidTest/java/com/jinof/apm/ApiAnnotationWorkflowTest.kt)。搜索标题与开关的位置、标签换行、结果点击和 Agent 页的控件检查见 [布局测试](../android/app/src/androidTest/java/com/jinof/apm/AlbumSearchLayoutTest.kt)。

## 构建与交付

Promise 格式、lint 和结构检查通过。59 项 Android JVM 测试、69 项 Android 15 模拟器测试、两次跨进程重启检查和 23 项 Python 测试均通过。Android lint 报告 0 个错误、7 条既有警告。主 APK 和测试 APK 均通过 API-only 检查。

交付包为 `android/APM-0.0.2-debug.apk`。它与隔离验收包 `/private/tmp/apm-090-search-tC290yZT/build-4/outputs/apk/debug/app-debug.apk` 的 SHA-256 均为 `1a5dced1420563670e96b692d169c62c215a27dfd13df8038fab3f442dc40caf`。

验收时 ADB 仅识别到模拟器，真机 23127PN0CC 的保留数据升级待设备连接。
