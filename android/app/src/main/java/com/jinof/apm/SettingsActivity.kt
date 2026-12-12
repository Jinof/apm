package com.jinof.apm

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openDockDestination(DockDestination.AGENT, showAgentSettings = true)
        finish()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModelSettingsScreen(isActive: Boolean, onBackToAgent: () -> Unit) {
    val context = LocalContext.current
    val store = remember { SettingsStore(context.applicationContext) }
    val editor = remember(context) {
        ViewModelProvider(context.settingsActivity())[ApiSettingsEditor::class.java].also { it.initialize(store) }
    }
    var status by remember { mutableStateOf("") }
    var discardChanges by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ApiProfile?>(null) }
    val hasRule = if (editor.editing) editor.draft.config.hasWifiRule else editor.profiles.profiles.any { it.config.hasWifiRule }
    val wifi = rememberWifiConnection(isActive && (hasRule || editor.wifiPickerOpen))
    fun returnToList() {
        if (editor.busy) return
        if (editor.dirty) discardChanges = true else { editor.closeEditor(); status = "" }
    }
    fun navigateUp() {
        if (editor.editing) returnToList() else onBackToAgent()
    }
    BackHandler(enabled = isActive, onBack = ::navigateUp)

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(if (!editor.editing) "API 设置" else if (
                    editor.profiles.profiles.none { it.id == editor.draft.id }
                ) "新增 API" else "编辑 API") },
                navigationIcon = {
                    IconButton(enabled = !editor.busy, onClick = ::navigateUp,
                        modifier = Modifier.testTag(if (editor.editing) "api_editor_back" else "settings_back_to_agent")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = if (editor.editing) "返回 API 列表" else "返回 Agent")
                    }
                },
            )
        },
    ) { padding ->
        if (editor.editing) {
            ApiProfileForm(editor, status, Modifier.padding(padding), wifi, store, onSave = {
                status = try {
                    editor.save(store)
                    if (editor.draft.id != editor.profiles.activeProfileId) "配置已保存，点击「启用」后生效"
                    else "API 设置已保存"
                } catch (e: IllegalArgumentException) { "保存失败，${e.message}" }
                catch (_: Exception) { "保存失败，请检查配置名称、API 地址、模型和密钥" }
            }, onDelete = { deleting = editor.draft })
        } else {
            Column(Modifier.fillMaxSize().padding(padding)) {
                OutlinedButton(shape = RoundedCornerShape(12.dp), enabled = !editor.busy, onClick = { status = ""; editor.add() },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)
                        .testTag("add_api_profile")) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("新增 API")
                }
                Text("当前使用：${editor.profiles.active.name}", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 20.dp).testTag("active_api_profile"))
                Text(status, modifier = Modifier.padding(horizontal = 20.dp).testTag("api_settings_status"))
                LazyColumn(Modifier.fillMaxSize().testTag("api_settings_list"),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
                    items(editor.profiles.profiles, key = { it.id }) { profile ->
                        ApiProfileRow(profile, profile.id == editor.profiles.activeProfileId, !editor.busy, wifi,
                            onEdit = { status = ""; editor.open(profile) },
                            onActivate = {
                                status = try {
                                    editor.activate(store, profile.id)
                                    if (profile.config.allowRemote) "已启用 ${profile.name}，下次任务生效"
                                    else "已选择 ${profile.name}；尚未允许传输，请在编辑中设置"
                                } catch (_: Exception) { "启用失败，请重试" }
                            })
                        HorizontalDivider()
                    }
                    item {
                        Text("每个 API 独立保存模型、密钥、并发度、合并张数和传输许可。启用后用于下一次任务，正在执行的任务继续使用原配置。",
                            modifier = Modifier.padding(vertical = 16.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
    if (discardChanges) AlertDialog(
        shape = RectangleShape,
        onDismissRequest = { discardChanges = false }, title = { Text("有未保存的修改") },
        text = { Text("返回列表会放弃当前草稿，已保存的配置不受影响。") },
        confirmButton = { TextButton(shape = RectangleShape, onClick = {
            discardChanges = false; editor.closeEditor(); status = ""
        }, modifier = Modifier.testTag("discard_profile_changes")) { Text("放弃修改并返回") } },
        dismissButton = { TextButton(shape = RectangleShape, onClick = { discardChanges = false },
            modifier = Modifier.testTag("keep_profile_changes")) { Text("继续编辑") } },
    )
    deleting?.let { profile -> AlertDialog(
        shape = RectangleShape,
        onDismissRequest = { deleting = null }, title = { Text("删除 ${profile.name}？") },
        text = { Text("将删除此配置及其密钥；照片和历史标注会保留。") },
        confirmButton = { TextButton(shape = RectangleShape, onClick = {
            deleting = null
            status = try { editor.delete(store, profile.id); "配置已删除" }
            catch (_: Exception) { "删除失败，请先启用其他配置" }
        }, modifier = Modifier.testTag("confirm_delete_profile")) { Text("删除") } },
        dismissButton = { TextButton(shape = RectangleShape, onClick = { deleting = null }) { Text("取消") } },
    ) }
}

@Composable
private fun ApiProfileRow(profile: ApiProfile, active: Boolean, enabled: Boolean, wifi: WifiConnection, onEdit: () -> Unit, onActivate: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp).testTag("api_profile_row_${profile.id}"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(profile.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("api_profile_name_${profile.id}"))
            val address = profile.config.forWifi(wifi.ssid).endpoint.ifBlank { "尚未填写地址" }
            val prefix = when {
                !profile.config.hasWifiRule -> ""
                profile.config.usesLan(wifi.ssid) -> "内网 · "
                else -> "Base URL · "
            }
            Text(prefix + address, style = MaterialTheme.typography.bodySmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("api_address_${profile.id}"))
            Text("模型：${profile.config.modelName.ifBlank { "未填写" }}", style = MaterialTheme.typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("并发度：${profile.config.concurrency}", style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("profile_concurrency_${profile.id}"))
            Text("每组 ${profile.config.mergeCount} 张", style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("profile_merge_count_${profile.id}"))
            Text(if (profile.config.allowRemote) "已允许传输" else "尚未允许传输", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(shape = RectangleShape, enabled = enabled, onClick = onEdit, modifier = Modifier.testTag("edit_profile_${profile.id}")) { Text("编辑") }
            val canActivate = enabled && !active
            Row(
                modifier = Modifier.testTag("activate_profile_${profile.id}")
                    .semantics { contentDescription = "启用配置 ${profile.name}" }
                    .toggleable(value = active, enabled = canActivate, role = Role.Switch,
                        onValueChange = { checked -> if (checked) onActivate() })
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(if (active) "已启用" else "启用", style = MaterialTheme.typography.labelMedium)
                // The row owns the switch action. Show the selected profile at normal contrast.
                Switch(checked = active, onCheckedChange = null, enabled = enabled)
            }
        }
    }
}

@Composable
private fun ApiProfileForm(editor: ApiSettingsEditor, status: String, modifier: Modifier, wifi: WifiConnection,
    store: SettingsStore, onSave: () -> Unit, onDelete: () -> Unit) {
    val draft = editor.draft
    val config = draft.config
    val enabled = !editor.busy
    Column(modifier.fillMaxSize().imePadding().testTag("api_profile_editor").verticalScroll(rememberScrollState())
        .padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("正在编辑：${draft.name}${if (editor.dirty) "（未保存）" else ""}", modifier = Modifier.testTag("editing_api_profile"))
        ProviderCard(editor, enabled, wifi, store)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("remote_consent")
                .toggleable(value = config.allowRemote, enabled = enabled, role = Role.Checkbox,
                    onValueChange = { editor.edit(config.copy(allowRemote = it)) }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = config.allowRemote, onCheckedChange = null, enabled = enabled)
            Text("允许将照片和搜索请求发送到此 API", modifier = Modifier.padding(start = 12.dp))
        }
        CountSetting("并发度", "api_concurrency", "api_concurrency", config.concurrency, enabled,
            "同时发送 1–8 个标注请求，默认 8。每个请求的照片数量由下面的合并张数决定。") {
            editor.edit(config.copy(concurrency = it))
        }
        CountSetting("合并张数", "merge_count", "api_merge_count", config.mergeCount, enabled,
            "默认 1 张。可将最多 8 张照片合成带编号的缩略图，一次请求分别标注。合并越多，单张细节越少，完整返回也可能更久。") {
            editor.edit(config.copy(mergeCount = it))
        }
        Button(shape = RectangleShape, enabled = enabled, onClick = onSave, modifier = Modifier.fillMaxWidth().testTag("save_settings")) { Text("保存 API 设置") }
        Text(status, modifier = Modifier.testTag("api_settings_status"))
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().testTag("multimodal_model_card"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("功能类别：多模态模型", style = MaterialTheme.typography.titleMedium)
            Text("用途：生成描述、标签、识别图片文字，规划自然语言搜索")
            Text("推荐模型", style = MaterialTheme.typography.titleSmall)
            ModelRecommendation("qwen3.6-35b-a3b", "Qwen3.6-35B-A3B NVFP4 · xspark 实测",
                "https://huggingface.co/nvidia/Qwen3.6-35B-A3B-NVFP4", enabled) { editor.edit(config.copy(modelName = it)) }
            Text("2026-09-23 在 xspark 实测完整照片标注约 10.52 秒，支持图片、OCR 与结构化输出。请确认 API 已提供该模型；其他服务使用其实际模型 ID。填入后仍需保存。",
                style = MaterialTheme.typography.bodySmall)
        }
        Text("手机上的 localhost 指手机本身。保存和启用不会发起请求。",
            style = MaterialTheme.typography.bodySmall)
        if (editor.profiles.profiles.any { it.id == draft.id }) {
            TextButton(shape = RectangleShape, enabled = enabled && draft.id != editor.profiles.activeProfileId,
                onClick = onDelete, modifier = Modifier.testTag("delete_api_profile")) { Text("删除此配置") }
            if (draft.id == editor.profiles.activeProfileId) Text("如需删除，请先启用其他配置。", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun CountSetting(
    label: String, tag: String, valueTag: String, count: Int, enabled: Boolean, hint: String, change: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label, modifier = Modifier.weight(1f))
            OutlinedButton(shape = RectangleShape, enabled = enabled && count > 1,
                onClick = { change(count - 1) }, modifier = Modifier.testTag("decrease_$tag")) { Text("减少") }
            Text(count.toString(), modifier = Modifier.testTag(valueTag))
            OutlinedButton(shape = RectangleShape, enabled = enabled && count < 8,
                onClick = { change(count + 1) }, modifier = Modifier.testTag("increase_$tag")) { Text("增加") }
        }
        Text(hint, style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderCard(editor: ApiSettingsEditor, enabled: Boolean, wifi: WifiConnection, store: SettingsStore) {
    val focus = LocalFocusManager.current
    val draft = editor.draft
    val config = draft.config
    val address = config.forWifi(wifi.ssid)
    val catalogKey = remember(address.endpoint, config.protocol, config.apiKey) {
        ApiProfiles.catalogKey(address)
    }
    val ids = editor.profiles.modelCatalogs[catalogKey].orEmpty()
    Column(Modifier.fillMaxWidth().testTag("provider_card"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(draft.name, editor::rename, enabled = enabled, singleLine = true, shape = RectangleShape,
            modifier = Modifier.fillMaxWidth().testTag("profile_name_input"), label = { Text("名称") })
        OutlinedTextField(config.endpoint, { editor.edit(config.copy(endpoint = it)) }, enabled = enabled, singleLine = true, shape = RectangleShape,
            modifier = Modifier.fillMaxWidth().testTag("endpoint_input"), label = { Text("Base URL") },
            placeholder = { Text("https://api.example.com/v1") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        WifiRuleFields(editor, wifi, enabled)
        OutlinedTextField(config.apiKey, { editor.edit(config.copy(apiKey = it)) }, enabled = enabled, singleLine = true, shape = RectangleShape,
            modifier = Modifier.fillMaxWidth().testTag("api_key_input"), label = { Text("API Key") },
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        val protocols = listOf(ApiProtocol.RESPONSES, ApiProtocol.MESSAGES)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            protocols.forEach { protocol ->
                SegmentedButton(selected = config.protocol == protocol, enabled = enabled,
                    shape = RectangleShape,
                    onClick = { focus.clearFocus(); editor.edit(config.copy(protocol = protocol)) },
                    modifier = Modifier.weight(1f).testTag("protocol_${protocol.id}"),
                    icon = {}) { Text(protocol.label, style = MaterialTheme.typography.labelMedium) }
            }
        }
        if (config.protocol == ApiProtocol.CHAT) {
            Text("当前使用旧版 Chat Completions。选择上方协议可切换。", style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(shape = RectangleShape, enabled = enabled, onClick = { focus.clearFocus(); editor.fetchModels(store) },
            modifier = Modifier.fillMaxWidth().testTag("fetch_models")) {
            Text(if (editor.fetchingModels) "正在获取模型…" else "获取模型列表")
        }
        if (editor.catalogStatus.isNotEmpty()) Text(editor.catalogStatus, modifier = Modifier.testTag("catalog_status"))
        OutlinedTextField(config.modelName, { editor.edit(config.copy(modelName = it)) }, enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag("model_input"), singleLine = true, shape = RectangleShape,
            label = { Text("模型") }, placeholder = { Text("选择或输入模型 ID") },
            trailingIcon = if (ids.isEmpty()) null else { {
                IconButton(enabled = enabled, onClick = { focus.clearFocus(); editor.modelPickerKey = catalogKey },
                    modifier = Modifier.testTag("choose_model")) {
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = "选择已获取的模型")
                }
            } })
        OutlinedButton(shape = RectangleShape, enabled = enabled, onClick = { focus.clearFocus(); editor.testConnection(store) },
            modifier = Modifier.fillMaxWidth().testTag("test_model_api")) {
            Text(if (editor.apiTesting) "连接中…" else "测试连接")
        }
        Text("使用所选模型发送一张生成的测试图片。", style = MaterialTheme.typography.bodySmall)
        Text(editor.apiTestStatus, modifier = Modifier.testTag("model_api_test_status"))
    }
    if (editor.modelPickerKey == catalogKey && ids.isNotEmpty()) AlertDialog(
        shape = RectangleShape,
        onDismissRequest = { editor.modelPickerKey = null }, title = { Text("选择模型") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("model_list")) {
                items(ids, key = { it }) { id ->
                    TextButton(shape = RectangleShape, onClick = { editor.edit(config.copy(modelName = id)) },
                        modifier = Modifier.fillMaxWidth().testTag("model_option_$id")) {
                        Text(id, modifier = Modifier.weight(1f))
                        if (id == config.modelName) Text("已选")
                    }
                }
            }
        },
        confirmButton = { TextButton(shape = RectangleShape, onClick = { editor.modelPickerKey = null }) { Text("关闭") } },
    )
}

@Composable
private fun WifiRuleFields(editor: ApiSettingsEditor, wifi: WifiConnection, enabled: Boolean) {
    val config = editor.draft.config
    val focus = LocalFocusManager.current
    fun setName(name: String) = editor.edit(config.copy(wifiSsid = name))
    OutlinedTextField(config.wifiSsid, ::setName,
        enabled = enabled, singleLine = true, shape = RectangleShape,
        modifier = Modifier.fillMaxWidth().testTag("wifi_ssid_input"), label = { Text("Wi-Fi 名称（选填）") },
        trailingIcon = {
            TextButton(enabled = enabled, shape = RectangleShape, modifier = Modifier.testTag("choose_wifi"),
                onClick = { focus.clearFocus(); editor.wifiPickerOpen = true }) { Text("选择") }
        },
        keyboardOptions = KeyboardOptions(autoCorrect = false))
    if (editor.wifiPickerOpen && enabled) {
        WifiPicker(wifi, editor.profiles, config.wifiSsid, ::setName) { editor.wifiPickerOpen = false }
    }
    OutlinedTextField(config.lanEndpoint, { editor.edit(config.copy(lanEndpoint = it)) },
        enabled = enabled, singleLine = true, shape = RectangleShape,
        modifier = Modifier.fillMaxWidth().testTag("lan_endpoint_input"), label = { Text("内网地址（选填）") },
        placeholder = { Text("http://192.168.2.10:3000/v1") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
    Text("Wi-Fi 名称完全匹配时使用内网地址，否则使用 Base URL。两项留空可关闭自动切换。",
        style = MaterialTheme.typography.bodySmall)
    if (!config.hasWifiRule) return
    Text("两个地址共用 API 密钥。不同网络可能同名，建议使用 HTTPS。", style = MaterialTheme.typography.bodySmall)
    val hint = when {
        config.wifiSsid.isBlank() || config.lanEndpoint.isBlank() -> "请同时填写 Wi-Fi 名称和内网地址"
        wifi.needsPermission -> "未授权读取 Wi-Fi 名称，当前使用 Base URL"
        wifi.locationOff -> "系统定位已关闭，当前使用 Base URL"
        wifi.ssid == null -> "未识别到 Wi-Fi，当前使用 Base URL"
        config.usesLan(wifi.ssid) -> "Wi-Fi 名称匹配，当前使用内网地址"
        else -> "Wi-Fi 名称不匹配，当前使用 Base URL"
    }
    Text(hint, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("wifi_route_status"))
    if (wifi.needsPermission && !editor.wifiPickerOpen) WifiPermission(enabled)
}

@Composable
private fun WifiPicker(
    wifi: WifiConnection, profiles: ApiProfiles, selected: String, onSelect: (String) -> Unit, onClose: () -> Unit,
) {
    val context = LocalContext.current
    val history = remember(context) { ViewModelProvider(context.settingsActivity())[WifiHistory::class.java] }
    val choices = wifiChoices(wifi.ssid, history.names.orEmpty(), profiles)
    var settingsError by remember { mutableStateOf(false) }
    AlertDialog(
        shape = RectangleShape, onDismissRequest = onClose, title = { Text("选择 Wi-Fi") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp).testTag("wifi_list"),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item {
                    when {
                        wifi.needsPermission -> WifiPermission(true)
                        wifi.locationOff -> Text("系统定位已关闭，无法读取当前 Wi-Fi。")
                        wifi.ssid == null -> Text("未识别到当前连接的 Wi-Fi。")
                    }
                }
                if (choices.isEmpty()) item { Text("暂无可选名称，也可以返回手动输入。") }
                items(choices.entries.toList()) { (name, source) ->
                    TextButton(onClick = { onSelect(name) }, shape = RectangleShape, modifier = Modifier.fillMaxWidth()) {
                        Text(name, modifier = Modifier.weight(1f))
                        Text(if (name == selected) "${source.label} · 已选" else source.label,
                            style = MaterialTheme.typography.labelSmall)
                    }
                }
                item {
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth().testTag("remember_wifi")
                        .toggleable(value = history.enabled, enabled = !history.changing, role = Role.Switch,
                            onValueChange = { history.setEnabled(it, wifi.ssid) }).heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("记住最近连接的 Wi-Fi", modifier = Modifier.weight(1f))
                        Switch(checked = history.enabled, onCheckedChange = null, enabled = !history.changing)
                    }
                    Text("仅在 APM 主界面打开时记录，最多在本机加密保存 20 个名称。关闭即清空记录。",
                        style = MaterialTheme.typography.bodySmall)
                    if (history.error.isNotEmpty()) Text(history.error, color = MaterialTheme.colorScheme.error)
                }
                item {
                    Text("Android 不提供完整的已保存列表。可前往系统设置连接其他 Wi-Fi，再回来选择。",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                    if (settingsError) Text("无法打开系统设置，请手动打开 Wi-Fi 设置。")
                }
            }
        },
        dismissButton = {
            TextButton(shape = RectangleShape, modifier = Modifier.testTag("system_wifi_settings"), onClick = {
                try { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
                catch (_: android.content.ActivityNotFoundException) { settingsError = true }
            }) { Text("系统 Wi-Fi 设置") }
        },
        confirmButton = { TextButton(shape = RectangleShape, onClick = onClose) { Text("关闭") } },
    )
}

@Composable
private fun WifiPermission(enabled: Boolean) {
    val context = LocalContext.current
    var denied by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        denied = it[Manifest.permission.ACCESS_FINE_LOCATION] != true
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("需要精确位置权限才能读取当前 Wi-Fi 名称。APM 不获取坐标。",
            style = MaterialTheme.typography.bodySmall)
        OutlinedButton(enabled = enabled, shape = RectangleShape, modifier = Modifier.testTag("wifi_permission"),
            onClick = {
                if (denied) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null)))
                else permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            }) { Text(if (denied) "前往系统设置授权" else "授权读取 Wi-Fi 名称") }
    }
}

private tailrec fun Context.settingsActivity(): ComponentActivity = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.settingsActivity()
    else -> error("API settings require an activity")
}

@Composable
private fun ModelRecommendation(model: String, description: String, documentationUrl: String, enabled: Boolean, onSelect: (String) -> Unit) {
    val uriHandler = LocalUriHandler.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(model, style = MaterialTheme.typography.bodyMedium)
            Text(description, style = MaterialTheme.typography.bodySmall)
        }
        TextButton(shape = RectangleShape, enabled = enabled, onClick = { onSelect(model) }, modifier = Modifier.testTag("recommend_$model")) { Text("填入") }
        TextButton(shape = RectangleShape, onClick = { uriHandler.openUri(documentationUrl) }) { Text("文档") }
    }
}
