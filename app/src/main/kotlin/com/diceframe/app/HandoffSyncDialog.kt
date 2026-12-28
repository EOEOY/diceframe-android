package com.diceframe.app

import android.app.Activity
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService

/**
 * Native Android UI for DiceFrame cross-device game handoff sync:
 * - Channel A: Direct / LAN / Tailscale peer sync (via /api/pairing + /api/sync/handoff/peers)
 * - Channel B: End-to-end encrypted WebDAV snapshot relay (/api/sync/handoff/webdav)
 *
 * Uses DfSheetDialog + HostStrings (zh-CN / en / ja / de / ru) exclusively so every dialog
 * matches DiceFrame's dark-gold aesthetic and follows the active WebView language.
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
            DfSheetDialog.showConfirm(
                activity = activity,
                title = HostStrings.t("ho_title"),
                message = HostStrings.t("ho_need_local"),
                positiveText = HostStrings.t("ok"),
            )
            return
        }

        DfSheetDialog.showActionSheet(
            activity = activity,
            title = HostStrings.t("ho_title"),
            subtitle = HostStrings.t("ho_sub"),
            items = listOf(
                DfSheetDialog.ActionItem(
                    title = HostStrings.t("ho_ch_lan"),
                    subtitle = HostStrings.t("ho_ch_lan_sub"),
                    badge = HostStrings.t("ho_ch_lan_badge"),
                    accent = true,
                ) { showPeersMenu() },
                DfSheetDialog.ActionItem(
                    title = HostStrings.t("ho_ch_dav"),
                    subtitle = HostStrings.t("ho_ch_dav_sub"),
                    badge = HostStrings.t("ho_ch_dav_badge"),
                    accent = true,
                ) { showWebDavMenu() },
                DfSheetDialog.ActionItem(
                    title = HostStrings.t("ho_ch_local"),
                    subtitle = HostStrings.t("ho_ch_local_sub"),
                ) { showLocalCatalog() },
            ),
        )
    }

    // ---- Channel A: Direct / LAN Peer Sync ----

    private fun showPeersMenu() {
        runWithLoading(HostStrings.t("ho_loading_peers")) {
            callLocalApi("GET", "/api/sync/handoff/peers")
        }.onSuccess { res ->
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
                        badge = HostStrings.t(if (full) "ho_mode_full" else "ho_mode_legacy"),
                        accent = true,
                    ) { compareWithPeer(p) }
                )
            }
            actions.add(
                DfSheetDialog.ActionItem(
                    title = HostStrings.t("ho_add_peer"),
                    subtitle = HostStrings.t("ho_add_peer_sub"),
                ) { showPairPeerForm() }
            )
            if (peerList.isNotEmpty()) {
                actions.add(
                    DfSheetDialog.ActionItem(
                        title = HostStrings.t("ho_del_peer"),
                        subtitle = HostStrings.t("ho_del_peer_sub"),
                        danger = true,
                    ) { showDeletePeerPicker(peerList) }
                )
            }

            DfSheetDialog.showActionSheet(
                activity = activity,
                title = HostStrings.t("ho_peers_title"),
                subtitle = HostStrings.t(if (peerList.isEmpty()) "ho_peers_empty_sub" else "ho_peers_sub"),
                items = actions,
                footerActionText = HostStrings.t("back"),
                onFooterAction = { show() },
            )
        }
    }

    private fun showPairPeerForm() {
        DfSheetDialog.showFormSheet(
            activity = activity,
            title = HostStrings.t("ho_pair_title"),
            subtitle = HostStrings.t("ho_pair_sub"),
            fields = listOf(
                DfSheetDialog.FormField(
                    key = "url",
                    label = HostStrings.t("ho_pair_url"),
                    hint = HostStrings.t("ho_pair_url_hint"),
                ),
                DfSheetDialog.FormField(
                    key = "label",
                    label = HostStrings.t("ho_pair_label"),
                    hint = HostStrings.t("ho_pair_label_hint"),
                ),
                DfSheetDialog.FormField(
                    key = "code",
                    label = HostStrings.t("ho_pair_code"),
                    hint = HostStrings.t("ho_pair_code_hint"),
                ),
                DfSheetDialog.FormField(
                    key = "password",
                    label = HostStrings.t("ho_pair_pw"),
                    hint = HostStrings.t("ho_pair_pw_hint"),
                    isPassword = true,
                ),
            ),
            submitText = HostStrings.t("ho_pair_submit"),
        ) { values, _ ->
            val url = values["url"].orEmpty().trim()
            if (url.isBlank()) {
                Toast.makeText(activity, HostStrings.t("ho_pair_url_empty"), Toast.LENGTH_SHORT).show()
                return@showFormSheet
            }
            val payload = JSONObject().apply {
                put("url", url)
                put("label", values["label"].orEmpty().trim())
                put("code", values["code"].orEmpty().trim())
                put("access_password", values["password"].orEmpty().trim())
            }
            runWithLoading(HostStrings.t("ho_pairing_loading")) {
                callLocalApi("POST", "/api/sync/handoff/peers/pair", payload)
            }.onSuccess { res ->
                val peer = res.json.optJSONObject("peer")
                if (peer != null) {
                    val modeTip = HostStrings.t(
                        if (peer.optBoolean("supports_handoff", false)) "ho_paired_full" else "ho_paired_legacy"
                    )
                    Toast.makeText(activity, modeTip, Toast.LENGTH_LONG).show()
                    compareWithPeer(peer)
                } else {
                    showPeersMenu()
                }
            }
        }
    }

    private fun showDeletePeerPicker(peers: List<JSONObject>) {
        val actions = peers.map { peer ->
            val peerId = peer.optString("id")
            DfSheetDialog.ActionItem(
                title = peer.optString("label").ifBlank { peer.optString("url") },
                subtitle = peer.optString("url"),
                badge = HostStrings.t("ho_remove"),
                danger = true,
            ) {
                runWithLoading(HostStrings.t("ho_removing_peer")) {
                    callLocalApi("DELETE", "/api/sync/handoff/peers/$peerId")
                }.onSuccess {
                    Toast.makeText(activity, HostStrings.t("ho_removed_toast"), Toast.LENGTH_SHORT).show()
                    showPeersMenu()
                }
            }
        }
        DfSheetDialog.showActionSheet(
            activity = activity,
            title = HostStrings.t("ho_del_peer"),
            subtitle = HostStrings.t("ho_del_peer_prompt"),
            items = actions,
            footerActionText = HostStrings.t("cancel"),
            onFooterAction = { showPeersMenu() },
        )
    }

    private fun compareWithPeer(peer: JSONObject) {
        val peerId = peer.optString("id")
        val peerName = peer.optString("label").ifBlank { peer.optString("url") }
        runWithLoading(HostStrings.t("ho_comparing_peer", peerName)) {
            callLocalApi("GET", "/api/sync/handoff/peers/$peerId/compare")
        }.onSuccess { res ->
            val mode = res.json.optString("mode", "handoff")
            val items = res.json.optJSONArray("items") ?: JSONArray()
            if (items.length() == 0) {
                DfSheetDialog.showConfirm(
                    activity = activity,
                    title = peerName,
                    message = HostStrings.t("ho_no_campaigns"),
                    positiveText = HostStrings.t("ok"),
                )
                return@onSuccess
            }

            val pcLabel = HostStrings.t("label_pc")
            val actions = mutableListOf<DfSheetDialog.ActionItem>()
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                actions.add(buildComparisonSheetItem(item, remoteLabel = pcLabel) {
                    showPeerItemActions(peer, mode, item)
                })
            }

            val sub = HostStrings.t(if (mode == "legacy_compat") "ho_compare_sub_legacy" else "ho_compare_sub_full")
            DfSheetDialog.showActionSheet(
                activity = activity,
                title = peerName,
                subtitle = sub,
                items = actions,
                footerActionText = HostStrings.t("ho_back_peers"),
                onFooterAction = { showPeersMenu() },
            )
        }
    }

    private fun showPeerItemActions(peer: JSONObject, mode: String, item: JSONObject) {
        val syncId = item.optString("sync_id")
        val worldName = item.optString("world_name").ifBlank { syncId }
        val hasLocal = item.optJSONObject("local") != null
        val hasRemote = item.optJSONObject("remote") != null

        val actions = mutableListOf<DfSheetDialog.ActionItem>()
        if (hasRemote) {
            actions.add(
                DfSheetDialog.ActionItem(
                    title = HostStrings.t("ho_pull_pc"),
                    subtitle = HostStrings.t("ho_pull_pc_sub"),
                    badge = HostStrings.t("ho_pull_badge"),
                    accent = true,
                ) {
                    executePeerTransfer(peer, isPush = false, syncId = syncId, strategy = "fast_forward")
                }
            )
        }
        if (hasLocal && mode != "legacy_compat") {
            actions.add(
                DfSheetDialog.ActionItem(
                    title = HostStrings.t("ho_push_pc"),
                    subtitle = HostStrings.t("ho_push_pc_sub"),
                    badge = HostStrings.t("ho_push_badge"),
                    accent = true,
                ) {
                    executePeerTransfer(peer, isPush = true, syncId = syncId, strategy = "fast_forward")
                }
            )
        }
        if (hasLocal && mode == "legacy_compat") {
            actions.add(
                DfSheetDialog.ActionItem(
                    title = HostStrings.t("ho_legacy_no_push"),
                    subtitle = HostStrings.t("ho_legacy_no_push_sub"),
                    badge = HostStrings.t("ho_tip_badge"),
                ) {
                    Toast.makeText(activity, HostStrings.t("ho_legacy_no_push_sub"), Toast.LENGTH_LONG).show()
                }
            )
        }

        DfSheetDialog.showActionSheet(
            activity = activity,
            title = worldName,
            subtitle = HostStrings.t("ho_status_line", statusBadge(item.optString("status"), HostStrings.t("label_pc"))),
            items = actions,
            footerActionText = HostStrings.t("cancel"),
        )
    }

    private fun executePeerTransfer(
        peer: JSONObject,
        isPush: Boolean,
        syncId: String,
        strategy: String,
    ) {
        val peerId = peer.optString("id")
        val path = if (isPush) "/api/sync/handoff/peers/$peerId/push" else "/api/sync/handoff/peers/$peerId/pull"
        val loadingMsg = HostStrings.t(if (isPush) "ho_pushing_pc" else "ho_pulling_pc")
        val payload = JSONObject().apply {
            put("sync_id", syncId)
            put("strategy", strategy)
        }

        runWithLoading(loadingMsg) {
            callLocalApi("POST", path, payload)
        }.onResult { res ->
            if (res.status == 409 || res.json.optString("error_code") == "HANDOFF_CONFLICT") {
                showConflictResolutionDialog(
                    targetLabel = HostStrings.t(if (isPush) "label_pc" else "label_phone"),
                    details = res.json.optJSONObject("details"),
                    onOverwrite = { executePeerTransfer(peer, isPush, syncId, "overwrite") },
                    onCopy = { executePeerTransfer(peer, isPush, syncId, "copy") },
                )
                return@onResult
            }
            if (res.status !in 200..299 || !res.json.optBoolean("ok", false)) {
                showError(
                    HostStrings.t("ho_sync_failed"),
                    res.errorMessage.ifBlank { res.json.optString("error", "HTTP ${res.status}") },
                )
                return@onResult
            }
            val backup = if (isPush) {
                res.json.optJSONObject("remote")?.optString("backup_file").orEmpty()
            } else {
                res.json.optString("backup_file")
            }
            val msg = buildString {
                append(HostStrings.t(if (isPush) "ho_pushed_ok" else "ho_pulled_ok"))
                if (backup.isNotBlank()) append(HostStrings.t("ho_backup_note", backup))
            }
            if (!isPush) {
                onLocalDataChanged()
            }
            DfSheetDialog.showConfirm(
                activity = activity,
                title = HostStrings.t("ho_sync_done"),
                message = msg,
                positiveText = HostStrings.t("ho_recompare"),
                onPositive = { compareWithPeer(peer) },
                negativeText = HostStrings.t("done"),
            )
        }
    }

    // ---- Channel B: WebDAV Encrypted Relay ----

    private fun showWebDavMenu() {
        runWithLoading(HostStrings.t("dav_loading_cfg")) {
            callLocalApi("GET", "/api/sync/handoff/webdav/config")
        }.onSuccess { res ->
            val cfg = res.json.optJSONObject("webdav") ?: JSONObject()
            val configured = cfg.optBoolean("enabled", false) && cfg.optString("url").isNotBlank()
            val encTag = HostStrings.t(if (cfg.optBoolean("encrypted", false)) "dav_enc_on" else "dav_enc_off")
            val options = mutableListOf<DfSheetDialog.ActionItem>()
            if (configured) {
                options.add(
                    DfSheetDialog.ActionItem(
                        title = HostStrings.t("dav_compare_btn"),
                        subtitle = HostStrings.t("dav_compare_sub"),
                        badge = encTag,
                        accent = true,
                    ) { compareWithWebDav() }
                )
            }
            options.add(
                DfSheetDialog.ActionItem(
                    title = HostStrings.t("dav_cfg_btn"),
                    subtitle = if (configured) cfg.optString("url") else HostStrings.t("dav_cfg_sub_empty"),
                ) { showWebDavConfigForm(cfg) }
            )

            DfSheetDialog.showActionSheet(
                activity = activity,
                title = HostStrings.t("dav_menu_title"),
                subtitle = if (configured) {
                    HostStrings.t("dav_menu_sub_set", cfg.optString("remote_dir", "diceframe-handoff"), encTag)
                } else {
                    HostStrings.t("dav_menu_sub_empty")
                },
                items = options,
                footerActionText = HostStrings.t("back"),
                onFooterAction = { show() },
            )
        }
    }

    private fun showWebDavConfigForm(existing: JSONObject) {
        val hasPw = existing.optBoolean("password_configured", false)
        val hasPp = existing.optBoolean("passphrase_configured", false)

        DfSheetDialog.showFormSheet(
            activity = activity,
            title = HostStrings.t("dav_form_title"),
            subtitle = HostStrings.t("dav_form_sub"),
            fields = listOf(
                DfSheetDialog.FormField(
                    key = "url",
                    label = HostStrings.t("dav_url"),
                    hint = HostStrings.t("dav_url_hint"),
                    initialValue = existing.optString("url"),
                ),
                DfSheetDialog.FormField(
                    key = "remote_dir",
                    label = HostStrings.t("dav_dir"),
                    hint = HostStrings.t("dav_dir_hint"),
                    initialValue = existing.optString("remote_dir", "diceframe-handoff"),
                ),
                DfSheetDialog.FormField(
                    key = "username",
                    label = HostStrings.t("dav_user"),
                    hint = HostStrings.t("dav_user_hint"),
                    initialValue = existing.optString("username"),
                ),
                DfSheetDialog.FormField(
                    key = "password",
                    label = HostStrings.t("dav_pw"),
                    hint = HostStrings.t(if (hasPw) "dav_pw_keep" else "dav_pw_hint"),
                    isPassword = true,
                ),
                DfSheetDialog.FormField(
                    key = "encrypted",
                    label = HostStrings.t("dav_enc_check"),
                    isCheckbox = true,
                    initialChecked = existing.optBoolean("encrypted", true),
                ),
                DfSheetDialog.FormField(
                    key = "passphrase",
                    label = HostStrings.t("dav_pp"),
                    hint = HostStrings.t(if (hasPp) "dav_pp_keep" else "dav_pp_hint"),
                    isPassword = true,
                ),
            ),
            submitText = HostStrings.t("dav_save"),
        ) { values, checks ->
            val url = values["url"].orEmpty().trim()
            val payload = JSONObject().apply {
                put("enabled", url.isNotBlank())
                put("url", url)
                put("remote_dir", values["remote_dir"].orEmpty().trim().ifBlank { "diceframe-handoff" })
                put("username", values["username"].orEmpty().trim())
                put("encrypted", checks["encrypted"] ?: true)
                val pw = values["password"].orEmpty()
                if (pw.isNotEmpty()) put("password", pw)
                val pp = values["passphrase"].orEmpty()
                if (pp.isNotEmpty()) put("passphrase", pp)
            }
            runWithLoading(HostStrings.t("dav_saving")) {
                callLocalApi("POST", "/api/sync/handoff/webdav/config", payload)
            }.onSuccess {
                Toast.makeText(activity, HostStrings.t("dav_saved"), Toast.LENGTH_SHORT).show()
                showWebDavMenu()
            }
        }
    }

    private fun compareWithWebDav() {
        runWithLoading(HostStrings.t("dav_comparing")) {
            callLocalApi("GET", "/api/sync/handoff/webdav/compare")
        }.onSuccess { res ->
            val items = res.json.optJSONArray("items") ?: JSONArray()
            if (items.length() == 0) {
                DfSheetDialog.showConfirm(
                    activity = activity,
                    title = HostStrings.t("dav_menu_title"),
                    message = HostStrings.t("dav_empty"),
                    positiveText = HostStrings.t("ok"),
                )
                return@onSuccess
            }
            val cloudLabel = HostStrings.t("label_cloud")
            val actions = mutableListOf<DfSheetDialog.ActionItem>()
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                actions.add(buildComparisonSheetItem(item, remoteLabel = cloudLabel) {
                    showWebDavItemActions(item)
                })
            }
            DfSheetDialog.showActionSheet(
                activity = activity,
                title = HostStrings.t("dav_cmp_title"),
                subtitle = HostStrings.t("dav_cmp_sub"),
                items = actions,
                footerActionText = HostStrings.t("dav_back"),
                onFooterAction = { showWebDavMenu() },
            )
        }
    }

    private fun showWebDavItemActions(item: JSONObject) {
        val syncId = item.optString("sync_id")
        val worldName = item.optString("world_name").ifBlank { syncId }
        val hasLocal = item.optJSONObject("local") != null
        val hasRemote = item.optJSONObject("remote") != null

        val actions = mutableListOf<DfSheetDialog.ActionItem>()
        if (hasLocal) {
            actions.add(
                DfSheetDialog.ActionItem(
                    title = HostStrings.t("dav_push_btn"),
                    subtitle = HostStrings.t("dav_push_sub"),
                    badge = HostStrings.t("dav_push_badge"),
                    accent = true,
                ) {
                    executeWebDavTransfer(isPush = true, syncId = syncId, strategy = "fast_forward")
                }
            )
        }
        if (hasRemote) {
            actions.add(
                DfSheetDialog.ActionItem(
                    title = HostStrings.t("dav_pull_btn"),
                    subtitle = HostStrings.t("dav_pull_sub"),
                    badge = HostStrings.t("ho_pull_badge"),
                    accent = true,
                ) {
                    executeWebDavTransfer(isPush = false, syncId = syncId, strategy = "fast_forward")
                }
            )
        }

        DfSheetDialog.showActionSheet(
            activity = activity,
            title = worldName,
            subtitle = HostStrings.t("ho_status_line", statusBadge(item.optString("status"), HostStrings.t("label_cloud"))),
            items = actions,
            footerActionText = HostStrings.t("cancel"),
        )
    }

    private fun executeWebDavTransfer(isPush: Boolean, syncId: String, strategy: String) {
        val path = if (isPush) "/api/sync/handoff/webdav/push" else "/api/sync/handoff/webdav/pull"
        val loadingMsg = HostStrings.t(if (isPush) "dav_pushing" else "dav_pulling")
        val payload = JSONObject().apply {
            put("sync_id", syncId)
            put("strategy", strategy)
        }

        runWithLoading(loadingMsg) {
            callLocalApi("POST", path, payload)
        }.onResult { res ->
            if (res.status == 409 || res.json.optString("error_code") == "HANDOFF_CONFLICT") {
                showConflictResolutionDialog(
                    targetLabel = HostStrings.t(if (isPush) "label_cloud_snap" else "label_phone_local"),
                    details = res.json.optJSONObject("details"),
                    onOverwrite = { executeWebDavTransfer(isPush, syncId, "overwrite") },
                    onCopy = if (isPush) null else ({ executeWebDavTransfer(false, syncId, "copy") }),
                )
                return@onResult
            }
            if (res.status !in 200..299 || !res.json.optBoolean("ok", false)) {
                showError(
                    HostStrings.t("dav_failed"),
                    res.errorMessage.ifBlank { res.json.optString("error", "HTTP ${res.status}") },
                )
                return@onResult
            }
            val backup = res.json.optString("backup_file")
            val msg = buildString {
                append(HostStrings.t(if (isPush) "dav_pushed_ok" else "dav_pulled_ok"))
                if (backup.isNotBlank()) append(HostStrings.t("ho_backup_note", backup))
            }
            if (!isPush) {
                onLocalDataChanged()
            }
            DfSheetDialog.showConfirm(
                activity = activity,
                title = HostStrings.t("dav_done"),
                message = msg,
                positiveText = HostStrings.t("ho_recompare"),
                onPositive = { compareWithWebDav() },
                negativeText = HostStrings.t("done"),
            )
        }
    }

    // ---- Local Catalog Inspection ----

    private fun showLocalCatalog() {
        runWithLoading(HostStrings.t("cat_scanning")) {
            callLocalApi("GET", "/api/sync/handoff/catalog")
        }.onSuccess { res ->
            val games = res.json.optJSONArray("games") ?: JSONArray()
            val text = buildString {
                append(HostStrings.t("cat_instance", res.json.optString("server_instance_id").ifBlank { HostStrings.t("cat_uninit") }))
                append("\n\n")
                if (games.length() == 0) {
                    append(HostStrings.t("cat_empty"))
                } else {
                    for (i in 0 until games.length()) {
                        val g = games.getJSONObject(i)
                        append("${i + 1}. ${g.optString("world_name").ifBlank { g.optString("game_key") }}\n")
                        append("   ${HostStrings.t("cat_round_mem", g.optInt("round_number"), g.optInt("memory_count"))}\n")
                        append("   sync_id: ${g.optString("sync_id")}\n")
                        val last = g.optString("last_synced_at")
                        if (last.isNotBlank()) append("   ${HostStrings.t("cat_last_sync", last)}\n")
                        append("\n")
                    }
                }
            }
            DfSheetDialog.showTextViewer(
                activity = activity,
                title = HostStrings.t("cat_title", games.length()),
                content = text.trim(),
            )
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
            append(HostStrings.t("conflict_intro"))
            if (localInfo != null) {
                append(HostStrings.t("conflict_local_row", localInfo.optInt("round_number"), localInfo.optInt("memory_count")))
            }
            if (remoteInfo != null) {
                append(HostStrings.t("conflict_remote_row", remoteInfo.optInt("round_number"), remoteInfo.optInt("memory_count")))
            }
            append(HostStrings.t("conflict_backup_tip", targetLabel))
        }

        DfSheetDialog.showConfirm(
            activity = activity,
            title = HostStrings.t("conflict_title"),
            message = msg,
            positiveText = HostStrings.t("conflict_overwrite", targetLabel),
            onPositive = onOverwrite,
            neutralText = if (onCopy != null) HostStrings.t("conflict_copy") else null,
            onNeutral = onCopy,
            negativeText = HostStrings.t("cancel"),
            danger = true,
        )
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
        val phoneLabel = HostStrings.t("label_phone")
        val locDesc = if (loc != null) {
            HostStrings.t("row_has", phoneLabel, loc.optInt("round_number"), loc.optInt("memory_count"))
        } else {
            HostStrings.t("row_none", phoneLabel)
        }
        val remDesc = if (rem != null) {
            HostStrings.t("row_has", remoteLabel, rem.optInt("round_number"), rem.optInt("memory_count"))
        } else {
            HostStrings.t("row_none", remoteLabel)
        }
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
        "up_to_date" -> HostStrings.t("st_up_to_date")
        "local_newer" -> HostStrings.t("st_local_newer")
        "remote_newer" -> HostStrings.t("st_remote_newer", remoteLabel)
        "local_only" -> HostStrings.t("st_local_only")
        "remote_only" -> HostStrings.t("st_remote_only", remoteLabel)
        "conflict" -> HostStrings.t("st_conflict")
        else -> status
    }

    private fun callLocalApi(method: String, path: String, body: JSONObject? = null): ApiResult {
        val baseUrl = ServerStateBus.current.url.trimEnd('/')
        if (baseUrl.isBlank()) {
            return ApiResult(0, JSONObject(), HostStrings.t("local_not_ready"))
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
        val block: () -> ApiResult,
    ) {
        fun onSuccess(handler: (ApiResult) -> Unit) {
            onResult { res ->
                if (res.status in 200..299 && res.json.optBoolean("ok", true)) {
                    handler(res)
                } else {
                    val errText = res.errorMessage.ifBlank { res.json.optString("error", "HTTP ${res.status}") }
                    DfSheetDialog.showConfirm(
                        activity = activity,
                        title = HostStrings.t("action_failed"),
                        message = errText,
                        positiveText = HostStrings.t("ok"),
                        danger = true,
                    )
                }
            }
        }

        fun onResult(handler: (ApiResult) -> Unit) {
            val loading = DfSheetDialog.showProgress(
                activity = activity,
                title = "",
                message = loadingMessage,
            )
            executor.execute {
                val res = block()
                activity.runOnUiThread {
                    loading.dismiss()
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        handler(res)
                    }
                }
            }
        }
    }

    private fun runWithLoading(
        message: String,
        block: () -> ApiResult,
    ): PendingCall = PendingCall(activity, executor, message, block)

    private fun showError(title: String, message: String) {
        DfSheetDialog.showConfirm(
            activity = activity,
            title = title,
            message = message,
            positiveText = HostStrings.t("ok"),
            danger = true,
        )
    }
}
