package com.diceframe.app

import android.app.Activity
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService

/**
 * Native Android UI for DiceFrame cross-device game handoff sync:
 * - Channel A: Direct / LAN / Tailscale peer sync (via /api/pairing + /api/sync/handoff/peers/*)
 * - Channel B: End-to-end encrypted WebDAV snapshot relay (/api/sync/handoff/webdav/*)
 *
 * All network operations run through the embedded local Python engine at 127.0.0.1:<port>
 * so packaging, memory extraction, 3-way conflict detection, backup creation, and AES-256-GCM
 * encryption stay 100% single-sourced with the desktop server.
 */
class HandoffSyncDialog(
    private val activity: Activity,
    private val executor: ExecutorService,
    private val onLocalDataChanged: () -> Unit,
) {
    private data class ApiResult(
        val status: Int,
        val json: JSONObject,
        val errorMessage: String = "",
    )

    fun show() {
        val snap = ServerStateBus.current
        if (snap.phase != ServerPhase.READY || snap.url.isBlank()) {
            AlertDialog.Builder(activity)
                .setTitle("跨端接力同步")
                .setMessage("请先切换到「本机全量引擎」并等待本地引擎就绪后，再进行跨端接力同步。")
                .setPositiveButton("确定", null)
                .show()
            return
        }

        DfSheetDialog.showActionSheet(
            activity = activity,
            title = "跨端接力同步",
            subtitle = "选择通道在 Windows 电脑与 Android 手机间无缝交接对局与长期记忆",
            items = listOf(
                DfSheetDialog.ActionItem(
                    title = "局域网 / 直连电脑同步",
                    subtitle = "扫码/配对码或密码直连电脑，一键拉取或推回对局",
                    badge = "直连",
                    accent = true,
                ) { showPeersMenu() },
                DfSheetDialog.ActionItem(
                    title = "WebDAV 云端加密中转",
                    subtitle = "通过坚果云 / Alist 等网盘端到端 AES-256-GCM 离线接力",
                    badge = "异地",
                    accent = true,
                ) { showWebDavMenu() },
                DfSheetDialog.ActionItem(
                    title = "查看本机可接力对局",
                    subtitle = "核对本机每局的回合数、记忆条数与 sync_id",
                ) { showLocalCatalog() },
            ),
        )
    }

    // ---- Channel A: Direct / LAN Peer Sync ----

    private fun showPeersMenu() {
        runWithLoading("正在读取已配对电脑…") {
            callLocalApi("GET", "/api/sync/handoff/peers")
        } onSuccess@{ res ->
            val peers = res.json.optJSONArray("peers") ?: JSONArray()
            val peerList = mutableListOf<JSONObject>()
            val actions = mutableListOf<DfSheetDialog.ActionItem>()
            for (i in 0 until peers.length()) {
                val p = peers.getJSONObject(i)
                peerList.add(p)
                val full = p.optBoolean("supports_handoff", true)
                val name = p.optString("label").ifBlank { p.optString("url") }
                actions.add(
                    DfSheetDialog.ActionItem(
                        title = name,
                        subtitle = p.optString("url"),
                        badge = if (full) "双向接力" else "旧版兼容",
                        accent = true,
                    ) { compareWithPeer(p) }
                )
            }
            actions.add(
                DfSheetDialog.ActionItem(
                    title = "+ 配对新电脑",
                    subtitle = "输入局域网 / Tailscale 地址与配对码或主访问密码",
                ) { showPairPeerForm() }
            )
            if (peerList.isNotEmpty()) {
                actions.add(
                    DfSheetDialog.ActionItem(
                        title = "删除已配对电脑",
                        subtitle = "移除不再使用的主机配对记录与本地令牌",
                        danger = true,
                    ) { showDeletePeerPicker(peerList) }
                )
            }

            DfSheetDialog.showActionSheet(
                activity = activity,
                title = "局域网 / 直连电脑",
                subtitle = if (peerList.isEmpty()) "尚未配对电脑，请点击下方添加" else "点击已配对电脑即可比对两端对局进度",
                items = actions,
                footerActionText = "返回上级",
                onFooterAction = { show() },
            )
        }
    }

    private fun showPairPeerForm() {
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(20)
            setPadding(pad, dp(12), pad, dp(4))
        }

        val hintText = TextView(activity).apply {
            text = "在电脑端 DiceFrame 打开「设置 → 设备配对」生成配对码，或直接填写电脑端主访问密码。"
            textSize = 12f
        }
        val urlInput = EditText(activity).apply {
            hint = "电脑地址，如 http://192.168.1.10:8080"
            setSingleLine(true)
        }
        val labelInput = EditText(activity).apply {
            hint = "备注名（可选，如 家里电脑）"
            setSingleLine(true)
        }
        val codeInput = EditText(activity).apply {
            hint = "一次性配对码（与下方密码二选一）"
            setSingleLine(true)
        }
        val passwordInput = EditText(activity).apply {
            hint = "或电脑主访问密码（选填）"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        container.addView(hintText)
        container.addView(urlInput)
        container.addView(labelInput)
        container.addView(codeInput)
        container.addView(passwordInput)

        AlertDialog.Builder(activity)
            .setTitle("配对新电脑")
            .setView(ScrollView(activity).apply { addView(container) })
            .setPositiveButton("配对并对比") { _, _ ->
                val url = urlInput.text.toString().trim()
                if (url.isBlank()) {
                    Toast.makeText(activity, "请输入电脑地址", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val payload = JSONObject().apply {
                    put("url", url)
                    put("label", labelInput.text.toString().trim())
                    put("code", codeInput.text.toString().trim())
                    put("access_password", passwordInput.text.toString().trim())
                }
                runWithLoading("正在连接并配对电脑…") {
                    callLocalApi("POST", "/api/sync/handoff/peers/pair", payload)
                } onSuccess@{ res ->
                    val peer = res.json.optJSONObject("peer")
                    if (peer != null) {
                        val modeTip = if (peer.optBoolean("supports_handoff", false)) {
                            "配对成功（支持完整双向接力与长期记忆同步）"
                        } else {
                            "配对成功（对方为旧版电脑端，已启用兼容拉取模式）"
                        }
                        Toast.makeText(activity, modeTip, Toast.LENGTH_LONG).show()
                        compareWithPeer(peer)
                    } else {
                        showPeersMenu()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showDeletePeerPicker(peers: List<JSONObject>) {
        val names = peers.map { "${it.optString("label")} (${it.optString("url")})" }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("删除已配对电脑")
            .setItems(names) { _, idx ->
                val peer = peers[idx]
                val peerId = peer.optString("id")
                runWithLoading("正在移除配对记录…") {
                    callLocalApi("DELETE", "/api/sync/handoff/peers/$peerId")
                } onSuccess@{
                    Toast.makeText(activity, "已删除配对", Toast.LENGTH_SHORT).show()
                    showPeersMenu()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun compareWithPeer(peer: JSONObject) {
        val peerId = peer.optString("id")
        val peerName = peer.optString("label").ifBlank { peer.optString("url") }
        runWithLoading("正在对比手机与「$peerName」的对局…") {
            callLocalApi("GET", "/api/sync/handoff/peers/$peerId/compare")
        } onSuccess@{ res ->
            val mode = res.json.optString("mode", "handoff")
            val items = res.json.optJSONArray("items") ?: JSONArray()
            if (items.length() == 0) {
                AlertDialog.Builder(activity)
                    .setTitle(peerName)
                    .setMessage("手机和电脑目前都没有可同步的对局。")
                    .setPositiveButton("确定", null)
                    .show()
                return@onSuccess
            }

            val actions = mutableListOf<DfSheetDialog.ActionItem>()
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                actions.add(buildComparisonSheetItem(item, remoteLabel = "电脑") {
                    showPeerItemActions(peer, mode, item)
                })
            }

            val sub = if (mode == "legacy_compat") {
                "旧版兼容模式：支持从电脑拉取存档，升级电脑端后自动开启双向接力"
            } else {
                "点击任意对局即可拉取到手机或推回电脑（含长期记忆）"
            }
            DfSheetDialog.showActionSheet(
                activity = activity,
                title = peerName,
                subtitle = sub,
                items = actions,
                footerActionText = "返回电脑列表",
                onFooterAction = { showPeersMenu() },
            )
        }
    }

    private fun showPeerItemActions(peer: JSONObject, mode: String, item: JSONObject) {
        val peerId = peer.optString("id")
        val syncId = item.optString("sync_id")
        val worldName = item.optString("world_name").ifBlank { syncId }
        val hasLocal = item.optJSONObject("local") != null
        val hasRemote = item.optJSONObject("remote") != null

        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (hasRemote) {
            actions.add("⬇️ 从电脑拉取到手机（含聊天记录与记忆）" to {
                executePeerTransfer(peer, isPush = false, syncId = syncId, strategy = "fast_forward")
            })
        }
        if (hasLocal && mode != "legacy_compat") {
            actions.add("⬆️ 推送手机进度到电脑" to {
                executePeerTransfer(peer, isPush = true, syncId = syncId, strategy = "fast_forward")
            })
        }
        if (hasLocal && mode == "legacy_compat") {
            actions.add("ℹ️ 旧版电脑暂不支持手机推送（升级电脑端后自动开启）" to {
                Toast.makeText(activity, "电脑端升级到含接力同步的版本后即可直接推送回电脑", Toast.LENGTH_LONG).show()
            })
        }

        AlertDialog.Builder(activity)
            .setTitle("$worldName · ${statusBadge(item.optString("status"), remoteLabel = "电脑")}")
            .setItems(actions.map { it.first }.toTypedArray()) { _, idx ->
                actions[idx].second.invoke()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun executePeerTransfer(
        peer: JSONObject,
        isPush: Boolean,
        syncId: String,
        strategy: String,
    ) {
        val peerId = peer.optString("id")
        val path = if (isPush) "/api/sync/handoff/peers/$peerId/push" else "/api/sync/handoff/peers/$peerId/pull"
        val loadingMsg = if (isPush) "正在推送接力包到电脑…" else "正在从电脑拉取并恢复接力包…"
        val payload = JSONObject().apply {
            put("sync_id", syncId)
            put("strategy", strategy)
        }

        runWithLoading(loadingMsg, handleConflictExternally = true) {
            callLocalApi("POST", path, payload)
        } onResult@{ res ->
            if (res.status == 409 || res.json.optString("error_code") == "HANDOFF_CONFLICT") {
                showConflictResolutionDialog(
                    targetLabel = if (isPush) "电脑" else "手机",
                    details = res.json.optJSONObject("details"),
                    onOverwrite = { executePeerTransfer(peer, isPush, syncId, "overwrite") },
                    onCopy = { executePeerTransfer(peer, isPush, syncId, "copy") },
                )
                return@onResult
            }
            if (res.status !in 200..299 || !res.json.optBoolean("ok", false)) {
                showError("同步失败", res.errorMessage.ifBlank { res.json.optString("error", "HTTP ${res.status}") })
                return@onResult
            }
            val backup = if (isPush) {
                res.json.optJSONObject("remote")?.optString("backup_file").orEmpty()
            } else {
                res.json.optString("backup_file")
            }
            val msg = buildString {
                append(if (isPush) "已推送到电脑！" else "已成功拉取到手机！")
                if (backup.isNotBlank()) append("\n覆盖前已自动留存备份：$backup")
            }
            if (!isPush) {
                onLocalDataChanged()
            }
            AlertDialog.Builder(activity)
                .setTitle("接力同步完成")
                .setMessage(msg)
                .setPositiveButton("重新对比") { _, _ -> compareWithPeer(peer) }
                .setNegativeButton("完成", null)
                .show()
        }
    }

    // ---- Channel B: WebDAV Encrypted Relay ----

    private fun showWebDavMenu() {
        runWithLoading("正在读取 WebDAV 配置…") {
            callLocalApi("GET", "/api/sync/handoff/webdav/config")
        } onSuccess@{ res ->
            val cfg = res.json.optJSONObject("webdav") ?: JSONObject()
            val configured = cfg.optBoolean("enabled", false) && cfg.optString("url").isNotBlank()
            val encTag = if (cfg.optBoolean("encrypted", false)) "已启用端到端加密" else "未加密"
            val options = mutableListOf<DfSheetDialog.ActionItem>()
            if (configured) {
                options.add(
                    DfSheetDialog.ActionItem(
                        title = "对比云端与本机对局",
                        subtitle = "查看两端状态，一键上传或拉取加密接力包",
                        badge = encTag,
                        accent = true,
                    ) { compareWithWebDav() }
                )
            }
            options.add(
                DfSheetDialog.ActionItem(
                    title = "配置 WebDAV 与端到端加密口令",
                    subtitle = if (configured) cfg.optString("url") else "支持坚果云、Alist、Nextcloud 或自建 WebDAV",
                ) { showWebDavConfigForm(cfg) }
            )

            DfSheetDialog.showActionSheet(
                activity = activity,
                title = "WebDAV 云端加密中转",
                subtitle = if (configured) "目录：${cfg.optString("remote_dir", "diceframe-handoff")} · $encTag" else "尚未配置 WebDAV 服务器",
                items = options,
                footerActionText = "返回上级",
                onFooterAction = { show() },
            )
        }
    }

    private fun showWebDavConfigForm(existing: JSONObject) {
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(20)
            setPadding(pad, dp(12), pad, dp(4))
        }

        val tip = TextView(activity).apply {
            text = "支持坚果云、Alist、Nextcloud 或自建 WebDAV。勾选加密后，所有对局包均在本机 AES-256-GCM 加密后上传，网盘无法查看内容。"
            textSize = 12f
        }
        val urlInput = EditText(activity).apply {
            hint = "WebDAV 地址，如 https://dav.jianguoyun.com/dav"
            setText(existing.optString("url"))
            setSingleLine(true)
        }
        val dirInput = EditText(activity).apply {
            hint = "云端目录名（默认 diceframe-handoff）"
            setText(existing.optString("remote_dir", "diceframe-handoff"))
            setSingleLine(true)
        }
        val userInput = EditText(activity).apply {
            hint = "WebDAV 账号 / 邮箱"
            setText(existing.optString("username"))
            setSingleLine(true)
        }
        val passInput = EditText(activity).apply {
            val hasPw = existing.optBoolean("password_configured", false)
            hint = if (hasPw) "应用密码（留空则保持已保存密码不变）" else "WebDAV 应用密码"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val encCheckbox = CheckBox(activity).apply {
            text = "启用端到端加密 (AES-256-GCM)"
            isChecked = existing.optBoolean("encrypted", true)
        }
        val passphraseInput = EditText(activity).apply {
            val hasPp = existing.optBoolean("passphrase_configured", false)
            hint = if (hasPp) "端到端加密口令（留空保持不变，PC 与手机须一致）" else "端到端加密口令（PC 与手机须一致）"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        container.addView(tip)
        container.addView(urlInput)
        container.addView(dirInput)
        container.addView(userInput)
        container.addView(passInput)
        container.addView(encCheckbox)
        container.addView(passphraseInput)

        AlertDialog.Builder(activity)
            .setTitle("配置 WebDAV 云端中转")
            .setView(ScrollView(activity).apply { addView(container) })
            .setPositiveButton("保存") { _, _ ->
                val url = urlInput.text.toString().trim()
                val payload = JSONObject().apply {
                    put("enabled", url.isNotBlank())
                    put("url", url)
                    put("remote_dir", dirInput.text.toString().trim().ifBlank { "diceframe-handoff" })
                    put("username", userInput.text.toString().trim())
                    put("encrypted", encCheckbox.isChecked)
                    val pw = passInput.text.toString()
                    if (pw.isNotEmpty()) put("password", pw)
                    val pp = passphraseInput.text.toString()
                    if (pp.isNotEmpty()) put("passphrase", pp)
                }
                runWithLoading("正在保存 WebDAV 配置…") {
                    callLocalApi("POST", "/api/sync/handoff/webdav/config", payload)
                } onSuccess@{
                    Toast.makeText(activity, "WebDAV 配置已保存", Toast.LENGTH_SHORT).show()
                    showWebDavMenu()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun compareWithWebDav() {
        runWithLoading("正在读取 WebDAV 云端目录并比对…") {
            callLocalApi("GET", "/api/sync/handoff/webdav/compare")
        } onSuccess@{ res ->
            val items = res.json.optJSONArray("items") ?: JSONArray()
            if (items.length() == 0) {
                AlertDialog.Builder(activity)
                    .setTitle("WebDAV 云端接力")
                    .setMessage("手机与云端目前都没有对局记录。")
                    .setPositiveButton("确定", null)
                    .show()
                return@onSuccess
            }
            val actions = mutableListOf<DfSheetDialog.ActionItem>()
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                actions.add(buildComparisonSheetItem(item, remoteLabel = "云端") {
                    showWebDavItemActions(item)
                })
            }
            DfSheetDialog.showActionSheet(
                activity = activity,
                title = "WebDAV 云端对局对比",
                subtitle = "点击对局即可上传本机进度或拉取云端加密快照",
                items = actions,
                footerActionText = "返回 WebDAV 菜单",
                onFooterAction = { showWebDavMenu() },
            )
        }
    }

    private fun showWebDavItemActions(item: JSONObject) {
        val syncId = item.optString("sync_id")
        val worldName = item.optString("world_name").ifBlank { syncId }
        val hasLocal = item.optJSONObject("local") != null
        val hasRemote = item.optJSONObject("remote") != null

        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (hasLocal) {
            actions.add("☁️⬆️ 上传手机进度到云端" to {
                executeWebDavTransfer(isPush = true, syncId = syncId, strategy = "fast_forward")
            })
        }
        if (hasRemote) {
            actions.add("☁️⬇️ 从云端拉取到手机" to {
                executeWebDavTransfer(isPush = false, syncId = syncId, strategy = "fast_forward")
            })
        }

        AlertDialog.Builder(activity)
            .setTitle("$worldName · ${statusBadge(item.optString("status"), remoteLabel = "云端")}")
            .setItems(actions.map { it.first }.toTypedArray()) { _, idx ->
                actions[idx].second.invoke()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun executeWebDavTransfer(isPush: Boolean, syncId: String, strategy: String) {
        val path = if (isPush) "/api/sync/handoff/webdav/push" else "/api/sync/handoff/webdav/pull"
        val loadingMsg = if (isPush) "正在加密并上传到 WebDAV…" else "正在从 WebDAV 下载解密并恢复…"
        val payload = JSONObject().apply {
            put("sync_id", syncId)
            put("strategy", strategy)
        }

        runWithLoading(loadingMsg, handleConflictExternally = true) {
            callLocalApi("POST", path, payload)
        } onResult@{ res ->
            if (res.status == 409 || res.json.optString("error_code") == "HANDOFF_CONFLICT") {
                showConflictResolutionDialog(
                    targetLabel = if (isPush) "云端快照" else "手机本地",
                    details = res.json.optJSONObject("details"),
                    onOverwrite = { executeWebDavTransfer(isPush, syncId, "overwrite") },
                    onCopy = if (isPush) null else ({ executeWebDavTransfer(false, syncId, "copy") }),
                )
                return@onResult
            }
            if (res.status !in 200..299 || !res.json.optBoolean("ok", false)) {
                showError("WebDAV 同步失败", res.errorMessage.ifBlank { res.json.optString("error", "HTTP ${res.status}") })
                return@onResult
            }
            val backup = res.json.optString("backup_file")
            val msg = buildString {
                append(if (isPush) "已上传到 WebDAV 云端！" else "已从 WebDAV 恢复到手机！")
                if (backup.isNotBlank()) append("\n覆盖前已自动留存备份：$backup")
            }
            if (!isPush) {
                onLocalDataChanged()
            }
            AlertDialog.Builder(activity)
                .setTitle("WebDAV 接力完成")
                .setMessage(msg)
                .setPositiveButton("重新对比") { _, _ -> compareWithWebDav() }
                .setNegativeButton("完成", null)
                .show()
        }
    }

    // ---- Local Catalog Inspection ----

    private fun showLocalCatalog() {
        runWithLoading("正在扫描本机对局…") {
            callLocalApi("GET", "/api/sync/handoff/catalog")
        } onSuccess@{ res ->
            val games = res.json.optJSONArray("games") ?: JSONArray()
            val text = buildString {
                append("实例 ID：${res.json.optString("server_instance_id").ifBlank { "(未初始化)" }}\n\n")
                if (games.length() == 0) {
                    append("本机暂无活跃对局。")
                } else {
                    for (i in 0 until games.length()) {
                        val g = games.getJSONObject(i)
                        append("${i + 1}. ${g.optString("world_name").ifBlank { g.optString("game_key") }}\n")
                        append("   回合：R${g.optInt("round_number")} · 记忆：${g.optInt("memory_count")} 条\n")
                        append("   sync_id：${g.optString("sync_id")}\n")
                        val last = g.optString("last_synced_at")
                        if (last.isNotBlank()) append("   上次同步：$last\n")
                        append("\n")
                    }
                }
            }
            val tv = TextView(activity).apply {
                this.text = text.trim()
                textSize = 12f
                setTextIsSelectable(true)
                setPadding(dp(20), dp(14), dp(20), dp(14))
            }
            AlertDialog.Builder(activity)
                .setTitle("本机可接力对局 (${games.length()})")
                .setView(ScrollView(activity).apply { addView(tv) })
                .setPositiveButton("确定", null)
                .show()
        }
    }

    // ---- Conflict Guard Dialog ----

    private fun showConflictResolutionDialog(
        targetLabel: String,
        details: JSONObject?,
        onOverwrite: () -> Unit,
        onCopy: (() -> Unit)?,
    ) {
        val localInfo = details?.optJSONObject("local")
        val remoteInfo = details?.optJSONObject("incoming") ?: details?.optJSONObject("remote")
        val msg = buildString {
            append("检测到两端自从上次同步以来均产生了新进度，系统已拦截自动覆盖以防数据丢失。\n\n")
            if (localInfo != null) {
                append("本地：第 ${localInfo.optInt("round_number")} 回合（记忆 ${localInfo.optInt("memory_count")} 条）\n")
            }
            if (remoteInfo != null) {
                append("对方：第 ${remoteInfo.optInt("round_number")} 回合（记忆 ${remoteInfo.optInt("memory_count")} 条）\n")
            }
            append("\n选择「强制覆盖$targetLabel」前，系统会自动把被覆盖方完整备份到 handoff_backups/ 目录。")
        }

        val builder = AlertDialog.Builder(activity)
            .setTitle("⚠ 检测到双端分叉冲突")
            .setMessage(msg)
            .setPositiveButton("覆盖$targetLabel（自动先备份）") { _, _ -> onOverwrite() }
            .setNegativeButton("取消", null)
        if (onCopy != null) {
            builder.setNeutralButton("另存为新局（保留两份）") { _, _ -> onCopy() }
        }
        builder.show()
    }

    // ---- HTTP & UI Helpers ----

    private fun buildComparisonSheetItem(
        item: JSONObject,
        remoteLabel: String,
        onTap: () -> Unit,
    ): DfSheetDialog.ActionItem {
        val world = item.optString("world_name").ifBlank { item.optString("sync_id") }
        val status = item.optString("status")
        val badge = statusBadge(status, remoteLabel)
        val loc = item.optJSONObject("local")
        val rem = item.optJSONObject("remote")
        val locDesc = if (loc != null) "手机 R${loc.optInt("round_number")} · 记忆${loc.optInt("memory_count")}" else "手机 无"
        val remDesc = if (rem != null) "$remoteLabel R${rem.optInt("round_number")} · 记忆${rem.optInt("memory_count")}" else "$remoteLabel 无"
        return DfSheetDialog.ActionItem(
            title = world,
            subtitle = "$locDesc   |   $remDesc",
            badge = badge,
            accent = status in setOf("remote_newer", "local_newer", "remote_only", "local_only"),
            danger = status == "conflict",
            onClick = onTap,
        )
    }

    private fun statusBadge(status: String, remoteLabel: String): String = when (status) {
        "up_to_date" -> "已同步"
        "local_newer" -> "手机较新"
        "remote_newer" -> "${remoteLabel}较新"
        "local_only" -> "仅手机有"
        "remote_only" -> "仅${remoteLabel}有"
        "conflict" -> "⚠ 分叉冲突"
        else -> status
    }

    private fun callLocalApi(method: String, path: String, body: JSONObject? = null): ApiResult {
        val baseUrl = ServerStateBus.current.url.trimEnd('/')
        if (baseUrl.isBlank()) {
            return ApiResult(0, JSONObject(), "本地引擎未就绪")
        }
        val token = DiceFrameService.getLocalAuthToken(activity)
        val conn = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 120_000
            setRequestProperty("X-TRPG-Confirm", "true")
            if (token.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        return try {
            if (body != null) {
                conn.outputStream.use { out ->
                    out.write(body.toString().toByteArray(Charsets.UTF_8))
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val raw = stream?.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }.orEmpty()
            val parsed = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
            ApiResult(code, parsed, if (code in 200..299) "" else parsed.optString("error", raw.take(300)))
        } catch (t: Throwable) {
            ApiResult(0, JSONObject(), t.message ?: t.javaClass.simpleName)
        } finally {
            conn.disconnect()
        }
    }

    private class PendingCall(
        val activity: Activity,
        val executor: ExecutorService,
        val loadingMessage: String,
        val handleConflictExternally: Boolean,
        val block: () -> ApiResult,
    ) {
        infix fun onSuccess(handler: (ApiResult) -> Unit) {
            onResult { res ->
                if (res.status in 200..299 && res.json.optBoolean("ok", true)) {
                    handler(res)
                } else {
                    val errText = res.errorMessage.ifBlank { res.json.optString("error", "请求失败 (HTTP ${res.status})") }
                    AlertDialog.Builder(activity)
                        .setTitle("操作失败")
                        .setMessage(errText)
                        .setPositiveButton("确定", null)
                        .show()
                }
            }
        }

        infix fun onResult(handler: (ApiResult) -> Unit) {
            val loading = AlertDialog.Builder(activity)
                .setMessage(loadingMessage)
                .setCancelable(false)
                .show()
            executor.execute {
                val res = block()
                activity.runOnUiThread {
                    runCatching { loading.dismiss() }
                    handler(res)
                }
            }
        }
    }

    private fun runWithLoading(
        message: String,
        handleConflictExternally: Boolean = false,
        block: () -> ApiResult,
    ): PendingCall = PendingCall(activity, executor, message, handleConflictExternally, block)

    private fun showError(title: String, message: String) {
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("确定", null)
            .show()
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()
}
