# APM — 照片管理与外部 AI 接口

APM 提供 Android 相册和 Python 命令行。照片目录、标注和搜索索引保存在本地；模型推理通过用户配置的外部 API 完成。仓库不包含模型权重、推理运行库、模型下载或服务部署代码。

## 当前功能

详见 [当前功能与数据边界](current-features.md)。

模型选型与速度、效果对比见 [xspark 多模态模型实测报告](benchmarks/xspark-vlm-2026-09-23/README.md)。并发吞吐与排队表现见 [Qwen3.6 MoE 并发实测](benchmarks/xspark-qwen-concurrency-2026-11-11/README.md)。

## Android

要求 Android 10（API 29）及以上。系统浅色和深色模式下，页面均为白底深色文字。桌面和启动页使用白底黑字 APM 图标。启动时加载环随“让照片，说出自己的故事”出现，照片墙就绪后启动屏淡出。

相册首行左对齐显示照片总数，第二行显示最早至最晚拍摄日期及包含首尾的天数。已标注的照片右下角显示带白边的绿色实心点，点标记可查看详情。向下浏览时，页头滚出后会悬浮显示屏内第一张照片的日期。每行五个方框在滑动时先就位，停稳后补齐缩略图。点相册右侧的放大镜打开「搜索照片」。默认按关键词查本地标注，也可以点「全部标签」按照片数浏览并搜索标签。切换标题右侧的「Agent 搜索」后，原输入、占位提示、「全部标签」和下方推荐标签继续显示。点放大镜、键盘搜索键、推荐标签或标签目录中的一项时，使用当前搜索方式。开启 Agent 后，由当前获准使用的 API 规划搜索词，再在本机查找匹配照片。两种模式共用结果列表，点照片查看原图。

热力图在白底上用浅灰表示空格，用从浅到深的四档绿色表示照片越来越多。日、周、月视图共用同一图例。

首次使用可在底部 Agent 点「选择照片」授权。下方依次是「标注所选」「开始全量标注」和任务进度。三个按钮的图标沿左侧对齐，文字在图标右侧。

从 Agent 标题右侧打开「设置」。点列表顶部圆角描边、背景透明的「新增 API」，或点已有条目右侧的「编辑」，进入直角 Provider 表单。配置说明和推荐模型直接显示在白底上。

| 从上到下 | 用法 |
|---|---|
| 名称 | 为这套配置命名，例如「家中」 |
| Base URL | 填服务根地址或带 `/v1` 的地址，例如 `https://gateway.example/proxy/v1` |
| Wi-Fi 名称（选填） | 点右侧「选择」或手动输入完整名称，例如 `xxx`，区分大小写和空格 |
| 内网地址（选填） | 填同一服务在该网络中的地址，例如 `http://192.168.2.10:3000/v1` |
| API Key | 填服务商密钥。允许匿名访问的服务可留空 |
| 协议 | 左右选择 OpenAI Responses 或 Anthropic Messages |
| 获取模型列表 | 读取 `GET /v1/models` 并立即加密保存。点模型栏右侧箭头可重新选择，也可手填模型 ID |
| 测试连接 | 开启下方的传输许可后，用当前草稿和所选模型发送一张生成的测试图 |

卡片下方可设置传输许可、标注并发度（1–8，默认 8）与合并张数（1–8，默认 1）。点「保存 API 设置」保存名称、连接信息和选用的模型。新配置默认选择 OpenAI Responses。升级前保存的配置继续使用 Chat Completions，编辑页会显示当前协议。密钥与模型目录均保存在 Android Keystore 加密的禁止备份文件中。

打开条目右侧的「启用」开关，该配置立即成为当前 API，先前的开关自动关闭。始终有一项处于开启状态。保存其他配置不会自动切换；新增配置不继承密钥或许可。手机上的 `localhost` 指手机本身。

要**按 Wi-Fi 自动切换地址**，先在 Base URL 填外出时使用的地址，例如自己的 Tailscale Funnel HTTPS 地址。点 Wi-Fi 名称右侧的「选择」，可选当前连接、最近连接和 API 已配置的名称。首次读取当前连接时，点「授权读取 Wi-Fi 名称」，允许使用应用期间访问精确位置，并开启系统定位。选中名称后填好内网地址并保存。连接指定网络时表单会显示「当前使用内网地址」。两个地址共用同一把 API 密钥，请只填写自己信任的服务。Wi-Fi 可能重名，建议使用 HTTPS。

**以前连过的网络**需要先在选择器里开启「记住最近连接的 Wi-Fi」。APM 从开启后开始记录主界面在前台时识别到的 Wi-Fi，最多在本机加密保存 20 个名称。关闭开关会清空历史，已保存的 API 配置不受影响。[Android 限制普通应用读取完整的已保存网络列表](https://developer.android.com/reference/android/net/wifi/WifiManager#getConfiguredNetworks())。找不到需要的名称时，可点「系统 Wi-Fi 设置」连接该网络，返回列表选择，也可以直接输入名称。

在其他网络、未授权、关闭定位或读不到名称时，APM 使用原来的 Base URL。列表显示当前生效的地址。切网只影响之后发起的请求和任务，已经开始的标注沿用启动时的地址。清空两项并保存即可关闭自动切换。旧配置默认不启用此功能。

保存设置不会发起请求。标注只发送内存缩略图，不附加身份候选或匿名框；Agent 只发送用户输入与搜索工具约定，不上传照片或本地身份目录。关闭许可后不能开始新任务；运行中的任务继续使用启动时的配置、合并张数和并发上限。全量及所选标注都按该上限分组处理；每组只发送一张图，结果按编号分别保存到原照片。整组校验失败时保留该组的旧标注，其他组继续。默认 1 张保留原来的单张行为；合并越多，单张细节越少，完整响应也可能更慢。

“测试连接”使用当前未保存的配置，生成一张 64×64 JPEG 并发送一次请求，验证单张图片的完整标注结构，可能产生 API 费用。测试不读取相册、不保存配置、不写入索引；修改配置后旧测试结果清除。

设置页推荐模型为 [Qwen3.6-35B-A3B NVFP4](https://huggingface.co/nvidia/Qwen3.6-35B-A3B-NVFP4)，点击“填入”使用模型 ID `qwen3.6-35b-a3b`。该模型已于 2026-09-23 接入 xspark 的 new-api：`http://192.168.2.10:3000/v1`，图片标注、OCR、连接测试与搜索规划均已通过实际调用，详见 [部署记录](xspark-qwen3.6-35b-a3b-nvfp4.md)。此前完整标注基准中位数为 10.52 秒，计数与 OCR 表现较好，但仍有空间关系错误，详见 [实测报告](benchmarks/xspark-vlm-2026-09-23/README.md)。其他兼容服务使用其实际模型 ID。点击推荐仅修改模型草稿，不自动保存或切换已有配置。详细协议见 [外部 API 契约](external-apis.md)。

## Python CLI

要求 Python 3.11+，运行时只用标准库。

```bash
uv tool install -e .
apm init
apm scan ~/Pictures

export APM_API_URL=https://api.example.com/v1
export APM_MODEL=your-vision-model
# 在本机环境中设置 APM_API_KEY；无鉴权的私有服务可不设置。
apm tag --allow-remote --limit 20
apm search 海边
```

地址和模型也可通过 `apm tag --api-url ... --model ...` 提供。非回环地址必须传入 `--allow-remote`。CLI 直接发送照片内容，支持 JPEG、PNG、WebP 和 GIF；其他格式仍可扫描和搜索。

默认数据库为 `~/.apm/apm.sqlite3`，可用 `--db` / `APM_DB` 修改。标注保留模型、提供方和提示词版本，重新标注追加记录，失败不覆盖已有结果。人物／宠物候选名称参数已移除。

已有索引也可通过 [apm-search](../skills/apm-search/SKILL.md) 做只读复合检索：

```bash
python3 skills/apm-search/scripts/search.py --query 天黑 --query 海边 --match all
```

## 构建与验证

```bash
make check PROMISE_CLI=/path/to/promise-cli
```

`android-check` 使用全新的 `/private/tmp/apm-build-<UUID>` 目录，执行 JVM 测试、lint、主 APK 和测试 APK 构建，并检查 APK 不包含模型权重或推理运行库。可指定尚不存在的 `APM_BUILD_DIR=/private/tmp/<unique-name>`。仪器测试仅在模拟器上运行，使用本地 mock API。

Android 版本号取自 [应用构建配置](../android/app/build.gradle.kts)。仓库内的本地交付包按 [AGENTS.md](../AGENTS.md) 保存在 `android/APM-0.0.2-debug.apk`。GitHub Release 的安装包按版本命名为 `APM-{version}.apk`。真实手机只对已安装的 `com.jinof.apm` 执行 `adb install -r` 保留数据更新，安装前后核对版本与数据库。

下载最新安装包和校验文件请前往 [GitHub Releases](https://github.com/Jinof/apm/releases/latest)。此前版本见 [0.2.0 发布说明](release-0.2.0.md)、[0.1.0 发布说明](release-0.1.0.md)、[0.0.8 发布说明](release-0.0.8.md) 和 [0.0.6 发布说明](release-0.0.6.md)。

本版检查结果见 [0.14.0 验收记录](roadmap-0.14.0-validation.md)。此前版本见 [0.13.0 验收记录](roadmap-0.13.0-validation.md)、[0.12.0 验收记录](roadmap-0.12.0-validation.md)、[0.11.0 验收记录](roadmap-0.11.0-validation.md)、[0.10.0 验收记录](roadmap-0.10.0-validation.md)、[0.9.0 验收记录](roadmap-0.9.0-validation.md)、[0.8.0 验收记录](roadmap-0.8.0-validation.md)、[0.7.0 验收记录](roadmap-0.7.0-validation.md)、[0.6.0 验收记录](roadmap-0.6.0-validation.md)、[0.5.0 验收记录](roadmap-0.5.0-validation.md)、[0.4.0 验收记录](roadmap-0.4.0-validation.md)、[0.3.0 验收记录](roadmap-0.3.0-validation.md)、[0.2.0 验收记录](roadmap-0.2.0-validation.md)、[0.1.0 验收记录](roadmap-0.1.0-validation.md)、[0.0.9 验收记录](roadmap-0.0.9-validation.md)、[0.0.8 验收记录](roadmap-0.0.8-validation.md)、[0.0.7 验收记录](roadmap-0.0.7-validation.md)、[0.0.6 验收记录](roadmap-0.0.6-validation.md) 和 [0.0.5 验收记录](roadmap-0.0.5-validation.md)。此前的 [API 设置验收](api-connections-validation.md) 和 [API-only 精简验收](api-only-validation.md) 是历史记录，包含本版已移除的功能。

## 推送标签发布 Android APK

[发布工作流](../.github/workflows/release.yml) 监听新推送的 `vX.Y.Z` 标签。三个版本段均为数字，必须与应用的 `versionName` 一致。请在包含工作流的提交上打标签。普通分支推送和移动或删除已有标签均不会发版。

### 首次配置签名

历史安装包使用同一张 Android 调试签名证书。仓库管理员需在 Actions Secrets 中配置 `APM_DEBUG_KEYSTORE_BASE64`，内容为原签名库的 Base64 编码。脚本使用 Android 默认调试别名 `androiddebugkey` 和默认调试密码，并核对证书的 SHA-256 指纹。在持有原签名库的 Mac 上，可通过标准输入设置该密钥。

```bash
base64 -i ~/.android/debug.keystore | gh secret set APM_DEBUG_KEYSTORE_BASE64 --repo Jinof/apm
```

这一步把签名私钥交给该仓库的 GitHub Actions。只有发布任务的签名步骤引用该密钥。缺少密钥或证书不匹配时，工作流会在发布前停止。

### 发版

先按版本维护 [Android 版本号](../android/app/build.gradle.kts)，为新构建递增 `versionCode`，完成检查并提交。以版本 `1.2.3` 为例，推送标签时使用以下命令。

```bash
git tag -a v1.2.3 -m "APM 1.2.3"
git push origin refs/tags/v1.2.3
```

在 [Actions](https://github.com/Jinof/apm/actions) 查看进度。构建任务在全新隔离目录运行 `make test android-check`，检查 Python、Android JVM、lint、主包及测试包的 API-only 约束和主包版本。开发机的完整 `make check` 另含 Promise 检查。

发布任务从 APK 读取 `versionName` 并核对标签。例如 `v1.2.3` 对应 `APM-1.2.3.apk`。用原证书签名后，工作流将安装包的 SHA-256 和完整文件名写入 `SHA256SUMS`，再把两份附件上传到草稿。发布前会复核标签对应的提交和两份附件的摘要。

从 [Releases](https://github.com/Jinof/apm/releases) 下载同一版本的 APK 和 `SHA256SUMS`，保留附件原名，在两份文件所在的目录执行 `shasum -a 256 -c SHA256SUMS`。上例校验通过时显示 `APM-1.2.3.apk: OK`。

如需重试，可在原运行页重跑失败任务。工作流仅补齐同一提交创建的草稿中缺少的附件。遇到其他草稿或摘要冲突时停止，保留已有附件。临时构建产物保留一天，过期后可重跑整套工作流。

[返回项目首页](../README.md)

本文中的命令均从仓库根目录执行。
