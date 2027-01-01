package com.diceframe.app

import android.content.Context
import java.util.Locale

/**
 * Localization table for Android host UI (English baseline with optional locale overrides).
 *
 * English (`en`) is the required source of truth; `zh-CN`, `ja`, `de`, and `ru` are optional
 * overrides that automatically fall back to `en` when omitted or blank. Defaults to the
 * device's system language on first launch and stays in sync whenever the WebView switches
 * language via `window.__DF_ANDROID__.syncLocale(...)`.
 */
object HostStrings {

    enum class Lang(val code: String) {
        ZH("zh-CN"),
        EN("en"),
        JA("ja"),
        DE("de"),
        RU("ru"),
    }

    private const val PREFS_NAME = "diceframe_android_prefs"
    private const val KEY_HOST_LOCALE = "host_locale"

    @Volatile
    private var current: Lang = fromSystemLocale()

    fun init(context: Context) {
        val saved = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HOST_LOCALE, null)
        current = if (!saved.isNullOrBlank()) normalize(saved) else fromSystemLocale()
    }

    fun setLocale(context: Context, raw: String) {
        val next = normalize(raw)
        current = next
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HOST_LOCALE, next.code)
            .apply()
    }

    fun currentLang(): Lang = current

    private fun fromSystemLocale(): Lang = normalize(Locale.getDefault().language)

    internal fun normalize(raw: String?): Lang {
        val lower = raw.orEmpty().trim().lowercase(Locale.ROOT)
        return when {
            lower.startsWith("zh") -> Lang.ZH
            lower.startsWith("ja") -> Lang.JA
            lower.startsWith("de") -> Lang.DE
            lower.startsWith("ru") -> Lang.RU
            else -> Lang.EN
        }
    }

    fun t(key: String, vararg args: Any): String = translate(current, key, *args)

    internal fun translate(lang: Lang, key: String, vararg args: Any): String {
        val entry = TABLE[key] ?: return key
        val template = resolveTemplate(entry, lang, key)
        return if (args.isEmpty()) template else runCatching {
            String.format(Locale.ROOT, template, *args)
        }.getOrDefault(template)
    }

    internal fun resolveTemplate(entry: Map<Lang, String>, lang: Lang, fallbackKey: String): String {
        return entry[lang]?.takeIf { it.isNotBlank() }
            ?: entry[Lang.EN]?.takeIf { it.isNotBlank() }
            ?: fallbackKey
    }

    internal fun tr(
        zh: String = "",
        en: String,
        ja: String = "",
        de: String = "",
        ru: String = "",
    ): Map<Lang, String> = buildMap {
        put(Lang.EN, en)
        if (zh.isNotBlank()) put(Lang.ZH, zh)
        if (ja.isNotBlank()) put(Lang.JA, ja)
        if (de.isNotBlank()) put(Lang.DE, de)
        if (ru.isNotBlank()) put(Lang.RU, ru)
    }

    private val TABLE: Map<String, Map<Lang, String>> = mapOf(
        // Common buttons & states
        "ok" to tr("确定", "OK", "OK", "OK", "ОК"),
        "cancel" to tr("取消", "Cancel", "キャンセル", "Abbrechen", "Отмена"),
        "close" to tr("关闭", "Close", "閉じる", "Schließen", "Закрыть"),
        "save" to tr("保存", "Save", "保存", "Speichern", "Сохранить"),
        "done" to tr("完成", "Done", "完了", "Fertig", "Готово"),
        "back" to tr("返回上级", "Back", "戻る", "Zurück", "Назад"),
        "unknown_error" to tr("未知错误", "Unknown error", "不明なエラー", "Unbekannter Fehler", "Неизвестная ошибка"),
        "action_failed" to tr("操作失败", "Action Failed", "操作に失敗しました", "Aktion fehlgeschlagen", "Ошибка операции"),
        "copied" to tr("已复制到剪贴板", "Copied to clipboard", "クリップボードにコピーしました", "In die Zwischenablage kopiert", "Скопировано в буфер обмена"),

        // Splash & engine lifecycle
        "preparing_env" to tr("正在准备运行环境…", "Preparing runtime environment…", "実行環境を準備しています…", "Laufzeitumgebung wird vorbereitet…", "Подготовка среды запуска…"),
        "starting_engine" to tr("正在启动 DiceFrame 引擎…", "Starting the DiceFrame engine…", "DiceFrame エンジンを起動しています…", "DiceFrame-Engine wird gestartet…", "Запуск движка DiceFrame…"),
        "verifying_assets" to tr("正在校验 DiceFrame 资源…", "Verifying DiceFrame assets…", "DiceFrame リソースを確認しています…", "DiceFrame-Ressourcen werden geprüft…", "Проверка ресурсов DiceFrame…"),
        "extracting_assets" to tr("正在解压 DiceFrame 核心与前端资源…", "Extracting DiceFrame core & UI assets…", "DiceFrame コアとUIリソースを展開しています…", "DiceFrame-Kern- & UI-Ressourcen werden entpackt…", "Распаковка ядра и ресурсов DiceFrame…"),
        "extracting_count" to tr("正在解压资源文件（已处理 %d 项）…", "Extracting assets (%d files)…", "リソースを展開中 (%d 件処理済み)…", "Ressourcen werden entpackt (%d Dateien)…", "Распаковка ресурсов (%d файлов)…"),
        "engine_ready" to tr("引擎就绪 (%s)", "Engine ready (%s)", "エンジン準備完了 (%s)", "Engine bereit (%s)", "Движок готов (%s)"),
        "engine_stopped" to tr("本地引擎已停止", "Local engine stopped", "ローカルエンジン停止", "Lokale Engine gestoppt", "Локальный движок остановлен"),
        "engine_failed" to tr("本地引擎启动失败：%s", "Local engine failed to start: %s", "ローカルエンジンの起動に失敗しました: %s", "Lokale Engine konnte nicht gestartet werden: %s", "Не удалось запустить локальный движок: %s"),
        "engine_failed_short" to tr("本地引擎启动失败", "Local engine failed", "エンジン起動失敗", "Engine-Start fehlgeschlagen", "Ошибка запуска движка"),
        "retry_start" to tr("重试启动", "Retry", "再試行", "Erneut versuchen", "Повторить"),
        "startup_scan" to tr("扫码配对或加入", "Scan to pair or join", "スキャンしてペアリング・参加", "Zum Koppeln oder Beitreten scannen", "Сканировать для подключения"),
        "remote_manual" to tr("手动输入地址", "Enter address manually", "アドレスを手入力", "Adresse manuell eingeben", "Ввести адрес вручную"),
        "download_started" to tr("开始下载：%s", "Downloading: %s", "ダウンロード開始: %s", "Download gestartet: %s", "Загрузка: %s"),
        "download_failed_toast" to tr("下载失败：%s", "Download failed: %s", "ダウンロード失敗: %s", "Download fehlgeschlagen: %s", "Ошибка загрузки: %s"),
        "export_saved_title" to tr("文件已保存", "File Saved", "ファイルを保存しました", "Datei gespeichert", "Файл сохранён"),
        "export_saved_msg" to tr("已导出：%s\n保存位置：%s\n\n你可以立即通过微信、QQ 或系统分享发送给其他设备。", "Exported: %s\nSaved to: %s\n\nYou can share it immediately to another device.", "出力完了: %s\n保存先: %s\n\n他のアプリで別端末へすぐ共有できます。", "Exportiert: %s\nGespeichert unter: %s\n\nDu kannst die Datei sofort an ein anderes Gerät senden.", "Экспортировано: %s\nПуть: %s\n\nВы можете сразу отправить файл на другое устройство."),
        "export_share_now" to tr("立即分享", "Share File", "今すぐ共有", "Jetzt teilen", "Поделиться"),
        "export_share_chooser" to tr("分享导出的 DiceFrame 文件", "Share exported DiceFrame file", "DiceFrame ファイルを共有", "Exportierte DiceFrame-Datei teilen", "Поделиться файлом DiceFrame"),
        "export_failed" to tr("文件导出失败：%s", "Export failed: %s", "エクスポート失敗: %s", "Export fehlgeschlagen: %s", "Ошибка экспорта: %s"),

        // Control Center
        "cc_title" to tr("DiceFrame 控制中心", "DiceFrame Control Center", "DiceFrame コントロールセンター", "DiceFrame Kontrollzentrum", "Центр управления DiceFrame"),
        "cc_cdesc" to tr("DiceFrame 控制中心", "DiceFrame Control Center", "DiceFrame コントロールセンター", "DiceFrame Kontrollzentrum", "Центр управления DiceFrame"),
        "cc_sub_remote" to tr("远程客户端 · %s", "Remote client · %s", "リモートクライアント · %s", "Remote-Client · %s", "Удалённый клиент · %s"),
        "cc_sub_local" to tr("本机全量引擎 v%s · %s", "Local engine v%s · %s", "ローカルエンジン v%s · %s", "Lokale Engine v%s · %s", "Локальный движок v%s · %s"),
        "cc_starting" to tr("启动中", "Starting", "起動中", "Wird gestartet", "Запуск"),
        "cc_handoff_title" to tr("跨端接力同步", "Cross-Device Handoff", "クロスデバイス引き継ぎ", "Geräteübergreifende Übergabe", "Перенос между устройствами"),
        "cc_handoff_sub" to tr("打开统一跨端接力页：离线文件导入导出、局域网直连、WebDAV 加密", "Open unified Handoff page: offline files, LAN direct sync, encrypted WebDAV", "統一引き継ぎページを開く（オフライン・LAN・WebDAV）", "Einheitliche Übergabeseite öffnen: Datei, LAN, WebDAV", "Открыть единую страницу переноса: файл, LAN, WebDAV"),
        "cc_handoff_badge" to tr("PC ↔ 手机", "PC ↔ Phone", "PC ↔ スマホ", "PC ↔ Handy", "ПК ↔ Телефон"),
        "cc_update_title" to tr("检查 App 更新", "Check for App Updates", "アプリの更新を確認", "Nach App-Updates suchen", "Проверить обновления"),
        "cc_update_badge_new" to tr("有新版", "Update", "更新あり", "Neu", "Обновление"),
        "cc_update_sub_new" to tr("发现新版 %s，支持原地覆盖升级", "New version %s available — in-place upgrade", "新バージョン %s が利用可能です（上書き更新可）", "Neue Version %s verfügbar – direktes Update", "Доступна версия %s — обновление поверх"),
        "cc_update_sub_default" to tr("核验官方发布通道，支持原地覆盖保留全部存档", "Check official release channel; keeps all saves", "公式リリースを確認（セーブデータは保持）", "Offiziellen Kanal prüfen (Spielstände bleiben erhalten)", "Проверка официального канала, сохранения останутся"),
        "cc_tile_back_local" to tr("切回本机引擎", "Use Local Engine", "ローカルに戻す", "Lokale Engine", "Локальный движок"),
        "cc_tile_back_local_sub" to tr("恢复手机内置后端", "Resume on-device engine", "端末内サーバーへ切替", "Integrierte Engine nutzen", "Встроенный движок"),
        "cc_tile_remote" to tr("连接远程主机", "Connect Remote", "リモート接続", "Remote-Host", "Удалённый хост"),
        "cc_tile_remote_sub" to tr("作为轻客户端连电脑", "Connect to PC / server", "PCやサーバーに接続", "Mit PC / Server verbinden", "Подключиться к ПК/серверу"),
        "cc_tile_reload" to tr("刷新当前页面", "Reload Page", "ページ再読込", "Seite neu laden", "Обновить страницу"),
        "cc_tile_reload_sub" to tr("重载界面，不重启引擎", "Refresh UI only", "UIのみ再読み込み", "Nur Oberfläche neu laden", "Только интерфейс"),
        "cc_tile_restart" to tr("重启本机引擎", "Restart Engine", "エンジン再起動", "Engine neu starten", "Перезапуск движка"),
        "cc_tile_restart_sub" to tr("保持端口 18765 重拉", "Restart on port 18765", "ポート18765で再起動", "Neustart auf Port 18765", "Перезапуск на порту 18765"),
        "cc_tile_reset_ui" to tr("重置内置前端", "Reset Built-in UI", "内蔵UIへ戻す", "UI zurücksetzen", "Сбросить UI"),
        "cc_tile_reset_ui_sub" to tr("清热更缓存，保存档", "Clear hot-update cache", "キャッシュ消去・セーブ保持", "Hot-Update-Cache leeren", "Очистить кэш, сохранить игры"),
        "cc_logs_title" to tr("查看 Python 引擎日志", "View Engine Logs", "エンジンログを表示", "Engine-Protokolle anzeigen", "Журнал движка Python"),
        "cc_logs_sub" to tr("排查问题或一键复制诊断日志", "Inspect or copy diagnostic logs", "診断ログの確認・コピー", "Diagnoseprotokolle ansehen oder kopieren", "Просмотр и копирование логов"),
        "cc_logs_badge" to tr("诊断", "Logs", "診断", "Logs", "Логи"),
        "cc_section_connect" to tr("连接与联机", "Connect & Play", "接続とマルチプレイ", "Verbinden & Spielen", "Подключение и игра"),
        "cc_section_device" to tr("设备与内容", "Device & Content", "デバイスとコンテンツ", "Gerät & Inhalte", "Устройство и контент"),
        "cc_section_system" to tr("系统与维护", "System & Maintenance", "システムとメンテナンス", "System & Wartung", "Система и обслуживание"),
        "cc_scan_title" to tr("扫一扫 · 配对 / 加入对局", "Scan to Pair / Join", "スキャンしてペアリング / 参加", "Scannen: koppeln / beitreten", "Сканировать: пара / вход в игру"),
        "cc_scan_sub" to tr("识别电脑配对码、联机邀请码、P2P 房间码或相册截图", "Scan PC pairing codes, invite codes, P2P room codes or album screenshots", "PCペアリングコード、招待コード、P2Pルームコード、アルバム画像を認識", "PC-Kopplungscodes, Einladungen, P2P-Raumcodes oder Galerie-Screenshots scannen", "Распознаёт коды сопряжения ПК, приглашения, P2P-комнаты и скриншоты из галереи"),
        "cc_scan_badge" to tr("QR", "QR", "QR", "QR", "QR"),
        "cc_tile_haptics" to tr("HD 触觉反馈", "HD Haptics", "HD 触覚フィードバック", "HD-Haptik", "HD-отклик"),
        "cc_tile_haptics_on" to tr("已开启 · %s", "On · %s", "オン · %s", "An · %s", "Вкл · %s"),
        "cc_tile_haptics_off" to tr("已关闭 · 点此试震", "Off · tap to test", "オフ · タップで試す", "Aus · zum Testen tippen", "Выкл · нажмите для теста"),
        "cc_tile_shake" to tr("摇一摇掷骰", "Shake to Roll", "シェイクでダイス", "Schütteln zum Würfeln", "Встряхнуть для броска"),
        "cc_tile_shake_on" to tr("已开启 · 试摇 d20", "On · test d20 roll", "オン · d20テスト", "An · d20 testen", "Вкл · тест d20"),
        "cc_tile_shake_off" to tr("已关闭", "Off", "オフ", "Aus", "Выкл"),
        "cc_tile_shake_no_sensor" to tr("无传感器", "No sensor", "センサーなし", "Kein Sensor", "Нет датчика"),
        "cc_tile_nfc" to tr("NFC 碰一碰", "NFC Tap", "NFC タッチ", "NFC-Tippen", "NFC-касание"),
        "cc_tile_nfc_unsupported" to tr("设备不支持 NFC", "NFC not supported", "NFC非対応", "NFC nicht unterstützt", "NFC не поддерживается"),
        "cc_tile_nfc_disabled" to tr("NFC 未开启", "NFC is off", "NFCがオフ", "NFC ist aus", "NFC выключен"),
        "cc_tile_nfc_ready" to tr("读卡 / 写卡 / 碰一碰传卡", "Read / write / tap-to-share cards", "読み取り / 書き込み / タッチ共有", "Karten lesen / schreiben / teilen", "Чтение / запись / передача карт"),
        "cc_tile_cards" to tr("本机角色卡库", "Local Card Vault", "ローカルキャラ庫", "Lokale Charakterkarten", "Локальные карты персонажей"),
        "cc_tile_cards_sub" to tr("查看 / 微信分享本机角色卡", "View / share local character cards", "キャラカードの確認・共有", "Karten ansehen / teilen", "Просмотр и отправка карт"),
        "paired_empty" to tr("暂无已配对的服务器。扫描电脑设置中的配对码即可连接。", "No paired servers. Scan the pairing code in your computer’s settings to connect.", "ペアリング済みのサーバーはありません。PC の設定にあるコードをスキャンしてください。", "Keine gekoppelten Server. Scanne den Kopplungscode in den PC-Einstellungen.", "Нет сопряжённых серверов. Отсканируйте код в настройках на компьютере."),
        "paired_hint" to tr("连接游玩或移除配对", "Connect or unpair", "接続またはペアリング解除", "Verbinden oder Kopplung aufheben", "Подключиться или отменить сопряжение"),
        "paired_badge" to tr("已配对", "Paired", "登録済み", "Gekoppelt", "Сопряжён"),
        "paired_action" to tr("选择对此服务器执行的操作", "Choose an action for this server", "サーバーの操作を選択", "Aktion für diesen Server wählen", "Выберите действие для сервера"),
        "paired_remove" to tr("移除配对", "Unpair", "ペアリング解除", "Entkoppeln", "Отменить сопряжение"),
        "paired_removed" to tr("已移除 %s", "Unpaired %s", "%s のペアリングを解除しました", "Kopplung mit %s aufgehoben", "Сопряжение с %s отменено"),
        "paired_origin" to tr("设备令牌按服务器来源分别保存", "Device tokens are stored separately for each origin", "デバイストークンはオリジンごとに保存されます", "Geräte-Token werden je Ursprung getrennt gespeichert", "Токены устройства хранятся отдельно для каждого источника"),
        "cc_tile_paired" to tr("已配对服务器", "Paired Servers", "ペアリング済みサーバー", "Gekoppelte Server", "Сопряжённые серверы"),
        "cc_tile_paired_sub" to tr("共 %d 台 · 一键连接", "%d paired · one-tap connect", "%d 台 · ワンタップ接続", "%d gekoppelt · Ein-Tipp-Verbindung", "%d шт. · подключение в один тап"),
        "cc_tile_webview" to tr("WebView 体检", "WebView Health", "WebView 診断", "WebView-Check", "Проверка WebView"),
        "cc_tile_webview_status" to tr("Chrome %d · %s", "Chrome %d · %s", "Chrome %d · %s", "Chrome %d · %s", "Chrome %d · %s"),
        "cc_tile_webview_sub" to tr("查看宿主诊断", "View host diagnostics", "ホスト診断を表示", "Host-Diagnose anzeigen", "Диагностика хоста"),

        // App Updater
        "upd_checking_msg" to tr("正在连接更新通道（%s）…", "Connecting to update channel (%s)…", "更新チャンネルに接続中 (%s)…", "Verbindung zum Update-Kanal (%s)…", "Подключение к каналу обновлений (%s)…"),
        "upd_check_failed" to tr("检查更新失败", "Update Check Failed", "更新確認に失敗", "Update-Prüfung fehlgeschlagen", "Ошибка проверки обновлений"),
        "upd_check_failed_body" to tr("当前版本：%s (code %d)\n\n原因：%s", "Current: %s (code %d)\n\nReason: %s", "現在: %s (code %d)\n\n原因: %s", "Aktuell: %s (Code %d)\n\nGrund: %s", "Текущая: %s (код %d)\n\nПричина: %s"),
        "upd_latest_title" to tr("已是最新版本", "Up to Date", "最新バージョンです", "Auf dem neuesten Stand", "Установлена последняя версия"),
        "upd_latest_body" to tr("当前版本：%s\n最新线上版本：%s", "Current version: %s\nLatest release: %s", "現在のバージョン: %s\n最新リリース: %s", "Aktuelle Version: %s\nNeueste Version: %s", "Текущая версия: %s\nПоследний релиз: %s"),
        "upd_found_title" to tr("发现新版本 %s", "Update Available: %s", "新バージョン %s", "Update verfügbar: %s", "Доступно обновление %s"),
        "upd_size_unknown" to tr("未知大小", "Unknown size", "サイズ不明", "Unbekannte Größe", "Размер неизвестен"),
        "upd_found_body_base" to tr("当前版本：%s (code %d)\n发现新版：%s (code %d)\n", "Current: %s (code %d)\nNew version: %s (code %d)\n", "現在: %s (code %d)\n新版: %s (code %d)\n", "Aktuell: %s (Code %d)\nNeue Version: %s (Code %d)\n", "Текущая: %s (код %d)\nНовая: %s (код %d)\n"),
        "upd_core_line" to tr("内置核心：v%s\n", "Core version: v%s\n", "内蔵コア: v%s\n", "Kernversion: v%s\n", "Версия ядра: v%s\n"),
        "upd_size_line" to tr("包体大小：%s\n", "Package size: %s\n", "パッケージサイズ: %s\n", "Paketgröße: %s\n", "Размер пакета: %s\n"),
        "upd_notes_header" to tr("\n更新说明：\n%s", "\nRelease notes:\n%s", "\n更新内容:\n%s", "\nÄnderungen:\n%s", "\nЧто нового:\n%s"),
        "upd_preserve_note" to tr("\n\n支持原地覆盖升级，本地存档与配置将完整保留。", "\n\nSupports in-place upgrade; all local saves and settings are preserved.", "\n\n上書き更新に対応しており、セーブデータと設定は保持されます。", "\n\nUnterstützt direktes Upgrade; lokale Spielstände und Einstellungen bleiben erhalten.", "\n\nПоддерживается обновление поверх; все сохранения и настройки останутся."),
        "upd_install_now" to tr("立即下载并安装", "Download & Install", "ダウンロードしてインストール", "Herunterladen & installieren", "Скачать и установить"),
        "upd_skip_version" to tr("忽略此版本", "Skip This Version", "このバージョンをスキップ", "Diese Version überspringen", "Пропустить эту версию"),
        "upd_skipped_toast" to tr("已忽略 %s，可随时在控制中心手动更新", "Skipped %s. You can update anytime from Control Center.", "%s をスキップしました。コントロールセンターからいつでも更新できます。", "%s übersprungen. Update jederzeit im Kontrollzentrum möglich.", "Версия %s пропущена. Обновиться можно в Центре управления."),
        "upd_later" to tr("稍后提醒", "Later", "あとで", "Später", "Позже"),
        "upd_dl_title" to tr("下载 %s", "Downloading %s", "%s をダウンロード中", "Lade %s herunter", "Загрузка %s"),
        "upd_dl_connecting" to tr("正在连接镜像节点…", "Connecting to download mirror…", "ダウンロードミラーに接続中…", "Verbindung zum Download-Mirror…", "Подключение к зеркалу загрузки…"),
        "upd_dl_progress" to tr("已下载 %.1f / %.1f MB (%d%%)", "Downloaded %.1f / %.1f MB (%d%%)", "%.1f / %.1f MB ダウンロード済み (%d%%)", "%.1f / %.1f MB geladen (%d%%)", "Загружено %.1f / %.1f МБ (%d%%)"),
        "upd_dl_progress_indet" to tr("已下载 %.1f MB…", "Downloaded %.1f MB…", "%.1f MB ダウンロード済み…", "%.1f MB geladen…", "Загружено %.1f МБ…"),
        "upd_dl_failed_title" to tr("下载失败", "Download Failed", "ダウンロード失敗", "Download fehlgeschlagen", "Ошибка загрузки"),
        "upd_open_browser" to tr("在浏览器打开下载页", "Open Release Page", "ブラウザで開く", "Im Browser öffnen", "Открыть в браузере"),
        "upd_perm_title" to tr("需要允许安装应用", "Install Permission Required", "インストール許可が必要です", "Installationsberechtigung erforderlich", "Требуется разрешение на установку"),
        "upd_perm_body" to tr("安装包校验通过！请在系统设置中允许 DiceFrame 安装更新包，返回后将自动继续覆盖升级。", "APK verified! Allow DiceFrame to install unknown apps in system settings, then return to continue upgrading.", "APKの検証に成功しました。システム設定でDiceFrameからのインストールを許可し、戻ると更新が続行されます。", "APK verifiziert! Erlaube DiceFrame in den Einstellungen die App-Installation und kehre dann zurück.", "APK проверен! Разрешите DiceFrame установку приложений в настройках системы и вернитесь для обновления."),
        "upd_perm_open" to tr("去开启权限", "Open Settings", "設定を開く", "Einstellungen öffnen", "Открыть настройки"),
        "upd_err_manifest" to tr("无法获取更新清单", "Unable to fetch update manifest", "更新マニフェストを取得できません", "Update-Manifest konnte nicht geladen werden", "Не удалось получить манифест обновлений"),
        "upd_err_sha" to tr("APK SHA-256 校验失败（镜像数据可能损坏）", "APK SHA-256 verification failed (mirror payload may be corrupted)", "APKのSHA-256検証に失敗しました", "APK-SHA-256-Prüfung fehlgeschlagen", "Ошибка проверки SHA-256 APK"),
        "upd_err_write" to tr("无法写入下载后的 APK 文件", "Unable to save downloaded APK file", "ダウンロードしたAPKを保存できません", "Heruntergeladene APK konnte nicht gespeichert werden", "Не удалось сохранить загруженный APK"),
        "upd_err_download" to tr("APK 下载失败", "APK download failed", "APKのダウンロードに失敗しました", "APK-Download fehlgeschlagen", "Не удалось загрузить APK"),

        // Reset UI / Remote Host / Logs
        "reset_ui_title" to tr("重置回内置前端", "Reset to Built-in UI", "内蔵UIにリセット", "Auf integrierte UI zurücksetzen", "Сбросить на встроенный UI"),
        "reset_ui_body" to tr("将清除外部下载的前端热更新包指向与 WebView 缓存，恢复到随 APK 内置的界面（不影响任何游戏存档与配置）。", "Clears external UI hot-update bundles and WebView cache, restoring the built-in interface without touching saves or settings.", "外部ダウンロードしたUI更新とキャッシュを消去し、内蔵UIへ戻します（セーブと設定には影響しません）。", "Löscht externe UI-Hot-Updates und WebView-Cache und stellt die integrierte Oberfläche wieder her (Spielstände bleiben unberührt).", "Очистит внешние пакеты обновления UI и кэш WebView, вернув встроенный интерфейс (сохранения не затронуты)."),
        "reset_ui_confirm" to tr("立即重置", "Reset Now", "リセットする", "Jetzt zurücksetzen", "Сбросить"),
        "reset_ui_toast" to tr("已重置回内置前端，正在重载…", "Built-in UI restored. Reloading…", "内蔵UIに戻しました。再読み込み中…", "Integrierte UI wiederhergestellt. Wird neu geladen…", "Встроенный UI восстановлен. Перезагрузка…"),
        "remote_title" to tr("连接远程 DiceFrame 服务器", "Connect Remote DiceFrame Server", "リモートサーバーに接続", "Mit Remote-Server verbinden", "Подключение к удалённому серверу"),
        "remote_sub" to tr("作为轻客户端接入你电脑或云服务器上的 DiceFrame 实例，随时可在控制中心切回本机全量引擎。", "Connect to DiceFrame running on your PC or cloud server. You can switch back to the local engine anytime.", "PCやクラウド上のDiceFrameに接続します。いつでもローカルエンジンに戻せます。", "Verbinde dich mit DiceFrame auf deinem PC oder Server. Rückkehr zur lokalen Engine jederzeit möglich.", "Подключение к DiceFrame на ПК или сервере. Вернуться к локальному движку можно в любой момент."),
        "remote_url_label" to tr("服务器地址", "Server URL", "サーバーURL", "Server-URL", "Адрес сервера"),
        "remote_url_hint" to tr("例如 http://192.168.1.10:8080 或 https://your-host", "e.g. http://192.168.1.10:8080 or https://your-host", "例: http://192.168.1.10:8080", "z. B. http://192.168.1.10:8080", "Напр. http://192.168.1.10:8080"),
        "remote_connect" to tr("连接", "Connect", "接続", "Verbinden", "Подключить"),
        "remote_url_empty" to tr("请输入服务器地址", "Please enter a server URL", "サーバーURLを入力してください", "Bitte Server-URL eingeben", "Введите адрес сервера"),
        "logs_title" to tr("DiceFrame Python 日志", "DiceFrame Engine Logs", "DiceFrame エンジンログ", "DiceFrame Engine-Logs", "Журнал движка DiceFrame"),
        "logs_not_started" to tr("(Python 引擎尚未启动)", "(Engine has not started yet)", "(エンジンはまだ起動していません)", "(Engine wurde noch nicht gestartet)", "(Движок ещё не запущен)"),
        "logs_empty" to tr("(暂无日志)", "(No logs yet)", "(ログはまだありません)", "(Noch keine Protokolle)", "(Логов пока нет)"),
        "logs_copy" to tr("复制日志", "Copy Logs", "ログをコピー", "Logs kopieren", "Копировать логи"),
        "local_not_ready" to tr("本地引擎尚未就绪，请稍候再试", "Local engine is not ready yet", "ローカルエンジンはまだ準備中です", "Lokale Engine ist noch nicht bereit", "Локальный движок ещё не готов"),
    )
}
