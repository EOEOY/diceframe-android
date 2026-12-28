package com.diceframe.app

import android.content.Context
import java.util.Locale

/**
 * 5-language localization table (zh-CN / en / ja / de / ru) for Android host UI.
 *
 * Mirrors DiceFrame frontend-v3's 5 registered locales. Defaults to the device's
 * system language on first launch and automatically stays in sync whenever the user
 * switches language inside the WebView via `window.__DF_ANDROID__.syncLocale(...)`.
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

    private fun normalize(raw: String?): Lang {
        val lower = raw.orEmpty().trim().lowercase(Locale.ROOT)
        return when {
            lower.startsWith("zh") -> Lang.ZH
            lower.startsWith("ja") -> Lang.JA
            lower.startsWith("de") -> Lang.DE
            lower.startsWith("ru") -> Lang.RU
            else -> Lang.EN
        }
    }

    fun t(key: String, vararg args: Any): String {
        val entry = TABLE[key] ?: return key
        val template = entry[current] ?: entry[Lang.EN] ?: key
        return if (args.isEmpty()) template else runCatching {
            String.format(Locale.ROOT, template, *args)
        }.getOrDefault(template)
    }

    private fun tr(zh: String, en: String, ja: String, de: String, ru: String): Map<Lang, String> = mapOf(
        Lang.ZH to zh,
        Lang.EN to en,
        Lang.JA to ja,
        Lang.DE to de,
        Lang.RU to ru,
    )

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
        "starting_engine" to tr("正在启动本地引擎…", "Starting local engine…", "ローカルエンジンを起動しています…", "Lokale Engine wird gestartet…", "Запуск локального движка…"),
        "verifying_assets" to tr("正在校验 DiceFrame 资源…", "Verifying DiceFrame assets…", "DiceFrame リソースを確認しています…", "DiceFrame-Ressourcen werden geprüft…", "Проверка ресурсов DiceFrame…"),
        "extracting_assets" to tr("正在解压 DiceFrame 核心与前端资源…", "Extracting DiceFrame core & UI assets…", "DiceFrame コアとUIリソースを展開しています…", "DiceFrame-Kern- & UI-Ressourcen werden entpackt…", "Распаковка ядра и ресурсов DiceFrame…"),
        "extracting_count" to tr("正在解压资源文件（已处理 %d 项）…", "Extracting assets (%d files)…", "リソースを展開中 (%d 件処理済み)…", "Ressourcen werden entpackt (%d Dateien)…", "Распаковка ресурсов (%d файлов)…"),
        "starting_python" to tr("正在启动本地 Python 引擎…", "Starting local Python engine…", "ローカル Python エンジンを起動しています…", "Lokale Python-Engine wird gestartet…", "Запуск встроенного Python-движка…"),
        "engine_ready" to tr("引擎就绪 (%s)", "Engine ready (%s)", "エンジン準備完了 (%s)", "Engine bereit (%s)", "Движок готов (%s)"),
        "engine_stopped" to tr("本地引擎已停止", "Local engine stopped", "ローカルエンジン停止", "Lokale Engine gestoppt", "Локальный движок остановлен"),
        "engine_failed" to tr("本地引擎启动失败：%s", "Local engine failed to start: %s", "ローカルエンジンの起動に失敗しました: %s", "Lokale Engine konnte nicht gestartet werden: %s", "Не удалось запустить локальный движок: %s"),
        "engine_failed_short" to tr("本地引擎启动失败", "Local engine failed", "エンジン起動失敗", "Engine-Start fehlgeschlagen", "Ошибка запуска движка"),
        "retry_start" to tr("重试启动", "Retry", "再試行", "Erneut versuchen", "Повторить"),
        "control_or_remote" to tr("控制中心 / 连接远程", "Control Center / Remote", "コントロール / リモート", "Kontrollzentrum / Remote", "Центр управления / Сервер"),
        "download_started" to tr("开始下载：%s", "Downloading: %s", "ダウンロード開始: %s", "Download gestartet: %s", "Загрузка: %s"),
        "download_failed_toast" to tr("下载失败：%s", "Download failed: %s", "ダウンロード失敗: %s", "Download fehlgeschlagen: %s", "Ошибка загрузки: %s"),

        // Control Center
        "cc_title" to tr("DiceFrame 控制中心", "DiceFrame Control Center", "DiceFrame コントロールセンター", "DiceFrame Kontrollzentrum", "Центр управления DiceFrame"),
        "cc_cdesc" to tr("DiceFrame 控制中心", "DiceFrame Control Center", "DiceFrame コントロールセンター", "DiceFrame Kontrollzentrum", "Центр управления DiceFrame"),
        "cc_sub_remote" to tr("远程客户端 · %s", "Remote client · %s", "リモートクライアント · %s", "Remote-Client · %s", "Удалённый клиент · %s"),
        "cc_sub_local" to tr("本机全量引擎 v%s · %s", "Local engine v%s · %s", "ローカルエンジン v%s · %s", "Lokale Engine v%s · %s", "Локальный движок v%s · %s"),
        "cc_starting" to tr("启动中", "Starting", "起動中", "Wird gestartet", "Запуск"),
        "cc_handoff_title" to tr("跨端接力同步", "Cross-Device Handoff", "クロスデバイス同期", "Geräteübergreifender Sync", "Синхронизация устройств"),
        "cc_handoff_sub" to tr("局域网直连电脑或 WebDAV 端到端加密中转", "Direct LAN PC sync or encrypted WebDAV relay", "LAN直結PCまたは暗号化WebDAVで進行を同期", "LAN-PC-Sync oder verschlüsseltes WebDAV-Relay", "Локальная сеть с ПК или шифрованный WebDAV"),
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

        // Handoff Sync Dialog
        "ho_title" to tr("跨端接力同步", "Cross-Device Handoff", "クロスデバイス同期", "Geräteübergreifender Sync", "Синхронизация устройств"),
        "ho_need_local" to tr("请先切换到「本机全量引擎」并等待本地引擎就绪后，再进行跨端接力同步。", "Switch to the Local Engine and wait until it is ready before using Cross-Device Handoff.", "クロスデバイス同期を使うには、ローカルエンジンに切り替えて準備完了までお待ちください。", "Wechsle zuerst zur lokalen Engine und warte, bis sie bereit ist.", "Переключитесь на локальный движок и дождитесь его запуска."),
        "ho_sub" to tr("选择通道在电脑与手机间无缝交接对局、聊天记录与长期记忆", "Choose a channel to sync campaigns, chat logs, and long-term memories between PC and phone", "PCとスマホ間でセッション・会話履歴・長期記憶を引き継ぐ方法を選択", "Wähle einen Kanal, um Kampagnen, Chats und Erinnerungen zwischen PC und Handy zu synchronisieren", "Выберите канал передачи кампаний, логов и памяти между ПК и телефоном"),
        "ho_ch_lan" to tr("局域网 / 直连电脑同步", "Direct / LAN PC Sync", "LAN / PC直結同期", "Direkt- / LAN-PC-Sync", "Прямая синхронизация с ПК (LAN)"),
        "ho_ch_lan_sub" to tr("配对码或密码直连电脑，一键拉取或推回对局", "Pair via code or password to pull or push campaigns", "ペアリングコードやパスワードでPCと直接同期", "Per Kopplungscode oder Passwort direkt mit dem PC abgleichen", "Сопряжение по коду или паролю для обмена кампаниями"),
        "ho_ch_lan_badge" to tr("直连", "Direct", "直結", "Direkt", "Прямо"),
        "ho_ch_dav" to tr("WebDAV 云端加密中转", "Encrypted WebDAV Relay", "WebDAV 暗号化クラウド同期", "Verschlüsseltes WebDAV-Relay", "Шифрованный WebDAV-обмен"),
        "ho_ch_dav_sub" to tr("通过坚果云 / Alist / Nextcloud 端到端 AES-256-GCM 离线接力", "Offline handoff via Nextcloud / Alist / Jianguoyun with AES-256-GCM", "Nextcloud / Alist 等でAES-256-GCM暗号化オフライン引き継ぎ", "Offline-Sync über Nextcloud / Alist mit AES-256-GCM", "Офлайн-передача через WebDAV с шифрованием AES-256-GCM"),
        "ho_ch_dav_badge" to tr("异地", "Cloud", "クラウド", "Cloud", "Облако"),
        "ho_ch_local" to tr("查看本机可接力对局", "Inspect Local Campaigns", "ローカル対局一覧を確認", "Lokale Kampagnen ansehen", "Локальные кампании"),
        "ho_ch_local_sub" to tr("核对本机每局的回合数、记忆条数与 sync_id", "Check round numbers, memory counts, and sync IDs", "各セッションのラウンド数・記憶数・sync_idを確認", "Runden, Erinnerungen und Sync-IDs prüfen", "Проверка раундов, памяти и sync_id"),

        "ho_loading_peers" to tr("正在读取已配对电脑…", "Loading paired computers…", "ペアリング済みPCを読み込み中…", "Gekoppelte PCs werden geladen…", "Загрузка сопряжённых ПК…"),
        "ho_peers_title" to tr("局域网 / 直连电脑", "Paired Computers", "ペアリング済みPC", "Gekoppelte Computer", "Сопряжённые компьютеры"),
        "ho_peers_empty_sub" to tr("尚未配对电脑，请点击下方添加", "No paired computers yet. Add one below.", "まだPCがありません。下から追加してください。", "Noch kein PC gekoppelt. Unten hinzufügen.", "Нет сопряжённых ПК. Добавьте ниже."),
        "ho_peers_sub" to tr("点击已配对电脑即可比对两端对局进度", "Tap a computer to compare campaigns on both devices", "PCをタップして双方の進行状況を比較", "PC antippen, um Kampagnen zu vergleichen", "Нажмите на ПК для сравнения кампаний"),
        "ho_mode_full" to tr("双向接力", "Full Sync", "双方向同期", "Vollsync", "Двусторонний"),
        "ho_mode_legacy" to tr("旧版兼容", "Legacy Pull", "旧版互換", "Legacy-Modus", "Совместимый"),
        "ho_add_peer" to tr("+ 配对新电脑", "+ Pair New Computer", "+ 新しいPCをペアリング", "+ Neuen PC koppeln", "+ Добавить новый ПК"),
        "ho_add_peer_sub" to tr("输入局域网 / Tailscale 地址与配对码或主访问密码", "Enter LAN / Tailscale URL with pairing code or access password", "LAN / Tailscale URLとペアリングコードまたはパスワードを入力", "LAN-/Tailscale-URL mit Code oder Passwort eingeben", "Введите адрес LAN/Tailscale и код или пароль"),
        "ho_del_peer" to tr("删除已配对电脑", "Remove Paired Computer", "ペアリング済みPCを削除", "Gekoppelten PC entfernen", "Удалить сопряжённый ПК"),
        "ho_del_peer_sub" to tr("移除不再使用的主机配对记录与本地令牌", "Remove saved host entry and token", "保存済みのホスト情報とトークンを削除", "Gespeicherten Host und Token entfernen", "Удалить запись хоста и токен"),
        "ho_pair_title" to tr("配对新电脑", "Pair New Computer", "新しいPCをペアリング", "Neuen PC koppeln", "Сопряжение с новым ПК"),
        "ho_pair_sub" to tr("在电脑端 DiceFrame 打开「设备配对」生成配对码，或直接填写电脑端主访问密码。", "Open Device Pairing on your PC to generate a one-time code, or enter its master access password.", "PC版DiceFrameで「デバイス連携」からコードを生成するか、マスターパスワードを入力してください。", "Erstelle auf dem PC einen Kopplungscode oder gib das Master-Passwort ein.", "Создайте код сопряжения на ПК или введите мастер-пароль."),
        "ho_pair_url" to tr("电脑地址", "Computer URL", "PCアドレス", "PC-Adresse", "Адрес ПК"),
        "ho_pair_url_hint" to tr("如 http://192.168.1.10:8080", "e.g. http://192.168.1.10:8080", "例: http://192.168.1.10:8080", "z. B. http://192.168.1.10:8080", "Напр. http://192.168.1.10:8080"),
        "ho_pair_label" to tr("设备备注（选填）", "Device Label (Optional)", "端末ラベル（任意）", "Gerätename (optional)", "Название устройства (необяз.)"),
        "ho_pair_label_hint" to tr("如 家里电脑", "e.g. Home PC", "例: 自宅PC", "z. B. Heim-PC", "Напр. Домашний ПК"),
        "ho_pair_code" to tr("一次性配对码（与下方密码二选一）", "One-Time Pairing Code (or Password below)", "ワンタイム連携コード（または下のパスワード）", "Einmal-Kopplungscode (oder Passwort unten)", "Одноразовый код (или пароль ниже)"),
        "ho_pair_code_hint" to tr("输入电脑端显示的配对码", "Enter code shown on desktop", "PCに表示されたコードを入力", "Code vom PC eingeben", "Введите код с ПК"),
        "ho_pair_pw" to tr("或电脑主访问密码（选填）", "Or Access Password (Optional)", "またはアクセスパスワード（任意）", "Oder Zugangspasswort (optional)", "Или пароль доступа (необяз.)"),
        "ho_pair_pw_hint" to tr("若已填配对码可留空", "Leave blank if using pairing code", "コード使用時は空欄で可", "Bei Code-Nutzung leer lassen", "Оставьте пустым при вводе кода"),
        "ho_pair_submit" to tr("配对并对比", "Pair & Compare", "連携して比較", "Koppeln & vergleichen", "Связать и сравнить"),
        "ho_pair_url_empty" to tr("请输入电脑地址", "Please enter the computer URL", "PCアドレスを入力してください", "Bitte PC-Adresse eingeben", "Введите адрес ПК"),
        "ho_pairing_loading" to tr("正在连接并配对电脑…", "Connecting and pairing…", "接続してペアリング中…", "Verbinde und kopple…", "Подключение и сопряжение…"),
        "ho_paired_full" to tr("配对成功（支持完整双向接力与长期记忆同步）", "Paired! Full two-way handoff & memory sync enabled.", "ペアリング完了（双方向同期・長期記憶対応）", "Gekoppelt! Vollständiger Zwei-Wege-Sync aktiv.", "Готово! Полная двусторонняя синхронизация активна."),
        "ho_paired_legacy" to tr("配对成功（对方为旧版电脑端，已启用兼容拉取模式）", "Paired in legacy pull mode (update PC for two-way handoff).", "ペアリング完了（旧版PCのため引き取り互換モード）", "Im Legacy-Pull-Modus gekoppelt (PC-Update für Push nötig).", "Сопряжено в режиме совместимости (только загрузка с ПК)."),
        "ho_remove" to tr("移除", "Remove", "削除", "Entfernen", "Удалить"),
        "ho_removing_peer" to tr("正在移除配对记录…", "Removing paired host…", "ペアリング情報を削除中…", "Kopplung wird entfernt…", "Удаление записи…"),
        "ho_removed_toast" to tr("已删除配对", "Paired computer removed", "ペアリングを削除しました", "Kopplung entfernt", "Сопряжение удалено"),
        "ho_del_peer_prompt" to tr("点击要移除的电脑主机记录（不影响电脑上的游戏存档）", "Tap a computer to remove it (does not delete PC saves)", "削除するPCを選択（PC上のセーブは消えません）", "PC zum Entfernen antippen (Spielstände bleiben erhalten)", "Выберите ПК для удаления (сохранения на ПК не удаляются)"),

        "ho_comparing_peer" to tr("正在对比手机与「%s」的对局…", "Comparing campaigns with %s…", "「%s」とセッションを比較中…", "Vergleiche Kampagnen mit %s…", "Сравнение кампаний с %s…"),
        "ho_no_campaigns" to tr("手机和电脑目前都没有可同步的对局。", "No campaigns found on either device.", "双方に同期可能なセッションがありません。", "Auf beiden Geräten wurden keine Kampagnen gefunden.", "На обоих устройствах нет кампаний."),
        "ho_compare_sub_legacy" to tr("旧版兼容模式：支持从电脑拉取存档，升级电脑端后自动开启双向接力", "Legacy mode: pull saves from PC; upgrade PC for full two-way sync", "旧版互換モード：PCからの引き取り対応（PC更新で双方向有効）", "Legacy-Modus: Spielstände vom PC laden (PC-Update für Push)", "Режим совместимости: загрузка с ПК (обновите ПК для отправки)"),
        "ho_compare_sub_full" to tr("点击任意对局即可拉取到手机或推回电脑（含长期记忆）", "Tap a campaign to pull to phone or push back to PC", "セッションを選んでスマホへ取得・PCへ送信（記憶含む）", "Kampagne antippen zum Laden oder Hochladen (inkl. Erinnerungen)", "Нажмите на кампанию для загрузки или отправки (с памятью)"),
        "ho_back_peers" to tr("返回电脑列表", "Back to Computers", "PC一覧へ戻る", "Zurück zur PC-Liste", "Назад к списку ПК"),
        "ho_pull_pc" to tr("从电脑拉取到手机", "Pull from PC to Phone", "PCからスマホへ取得", "Vom PC auf Handy laden", "Загрузить с ПК на телефон"),
        "ho_pull_pc_sub" to tr("同步最新状态、聊天记录、媒体与长期记忆（覆盖前自动备份）", "Sync state, chat log, media & memories (auto-backup before overwrite)", "状態・会話・画像・記憶を同期（上書き前に自動バックアップ）", "Status, Chat, Medien & Erinnerungen laden (mit Auto-Backup)", "Состояние, чат, медиа и память (с автобэкапом)"),
        "ho_pull_badge" to tr("拉取", "Pull", "取得", "Laden", "Скачать"),
        "ho_push_pc" to tr("推送手机进度到电脑", "Push Phone Progress to PC", "スマホの進行をPCへ送信", "Fortschritt an PC senden", "Отправить прогресс на ПК"),
        "ho_push_pc_sub" to tr("把手机离线游玩的新回合与记忆完整交接回电脑", "Hand off new offline rounds & memories back to PC", "オフラインで進めたラウンドと記憶をPCへ反映", "Offline gespielte Runden & Erinnerungen an PC senden", "Передать новые раунды и память обратно на ПК"),
        "ho_push_badge" to tr("推送", "Push", "送信", "Senden", "Отправить"),
        "ho_legacy_no_push" to tr("旧版电脑暂不支持手机推送", "Push requires updated PC host", "旧版PCは送信非対応", "Push benötigt PC-Update", "Отправка требует обновления ПК"),
        "ho_legacy_no_push_sub" to tr("电脑端合入跨端接力更新后自动开启双向推送", "Upgrade desktop DiceFrame to enable pushing back", "PC版をアップデートすると双方向送信が有効になります", "Aktualisiere DiceFrame auf dem PC für Push-Sync", "Обновите DiceFrame на ПК для двусторонней передачи"),
        "ho_tip_badge" to tr("提示", "Info", "情報", "Info", "Инфо"),
        "ho_status_line" to tr("当前状态：%s", "Status: %s", "状態: %s", "Status: %s", "Статус: %s"),
        "ho_pushing_pc" to tr("正在推送接力包到电脑…", "Pushing handoff package to PC…", "PCへ引き継ぎパッケージを送信中…", "Sende Sync-Paket an PC…", "Отправка пакета на ПК…"),
        "ho_pulling_pc" to tr("正在从电脑拉取并恢复接力包…", "Pulling & restoring from PC…", "PCから取得して復元中…", "Lade & stelle vom PC wieder her…", "Загрузка и восстановление с ПК…"),
        "ho_sync_failed" to tr("同步失败", "Sync Failed", "同期に失敗しました", "Synchronisation fehlgeschlagen", "Ошибка синхронизации"),
        "ho_pushed_ok" to tr("已推送到电脑！", "Pushed to PC successfully!", "PCへ送信しました！", "Erfolgreich an PC gesendet!", "Успешно отправлено на ПК!"),
        "ho_pulled_ok" to tr("已成功拉取到手机！", "Pulled to phone successfully!", "スマホへ取得しました！", "Erfolgreich auf Handy geladen!", "Успешно загружено на телефон!"),
        "ho_backup_note" to tr("\n覆盖前已自动留存备份：%s", "\nBackup saved before overwrite: %s", "\n上書き前のバックアップ: %s", "\nBackup vor Überschreiben gespeichert: %s", "\nРезервная копия перед заменой: %s"),
        "ho_sync_done" to tr("接力同步完成", "Handoff Complete", "同期完了", "Synchronisation abgeschlossen", "Синхронизация завершена"),
        "ho_recompare" to tr("重新对比", "Compare Again", "再比較", "Erneut vergleichen", "Сравнить снова"),

        // WebDAV
        "dav_loading_cfg" to tr("正在读取 WebDAV 配置…", "Loading WebDAV settings…", "WebDAV設定を読み込み中…", "WebDAV-Einstellungen werden geladen…", "Загрузка настроек WebDAV…"),
        "dav_enc_on" to tr("端到端加密", "E2E Encrypted", "E2E暗号化", "E2E-verschlüsselt", "E2E шифрование"),
        "dav_enc_off" to tr("未加密", "Unencrypted", "暗号化なし", "Unverschlüsselt", "Без шифрования"),
        "dav_compare_btn" to tr("对比云端与本机对局", "Compare Cloud & Local Campaigns", "クラウドとローカルを比較", "Cloud & lokale Kampagnen vergleichen", "Сравнить облако и локальные игры"),
        "dav_compare_sub" to tr("查看两端状态，一键上传或拉取加密接力包", "Inspect status and upload or pull handoff snapshots", "双方の状態を確認しアップロードまたは取得", "Status prüfen und Snapshots hoch-/herunterladen", "Просмотр статуса, загрузка и отправка снимков"),
        "dav_cfg_btn" to tr("配置 WebDAV 与端到端加密口令", "Configure WebDAV & Encryption", "WebDAVと暗号化パスフレーズを設定", "WebDAV & Verschlüsselung konfigurieren", "Настроить WebDAV и шифрование"),
        "dav_cfg_sub_empty" to tr("支持坚果云、Alist、Nextcloud 或自建 WebDAV", "Works with Nextcloud, Alist, Jianguoyun, or self-hosted WebDAV", "Nextcloud・Alist・自前WebDAVに対応", "Kompatibel mit Nextcloud, Alist oder eigenem WebDAV", "Поддержка Nextcloud, Alist и своего WebDAV"),
        "dav_menu_title" to tr("WebDAV 云端加密中转", "WebDAV Cloud Relay", "WebDAV クラウド中継", "WebDAV Cloud-Relay", "Облачный WebDAV-обмен"),
        "dav_menu_sub_set" to tr("目录：%s · %s", "Folder: %s · %s", "フォルダ: %s · %s", "Ordner: %s · %s", "Папка: %s · %s"),
        "dav_menu_sub_empty" to tr("尚未配置 WebDAV 服务器", "WebDAV server not configured yet", "WebDAVサーバー未設定", "WebDAV-Server noch nicht konfiguriert", "Сервер WebDAV ещё не настроен"),
        "dav_form_title" to tr("配置 WebDAV 云端中转", "Configure WebDAV Relay", "WebDAVクラウド設定", "WebDAV-Relay konfigurieren", "Настройка WebDAV-обмена"),
        "dav_form_sub" to tr("勾选加密后，对局包均在本机 AES-256-GCM 加密后上传，网盘无法查看内容。", "When encryption is enabled, packages are encrypted locally with AES-256-GCM before upload.", "暗号化を有効にすると、端末上でAES-256-GCM暗号化してからアップロードされます。", "Bei aktivierter Verschlüsselung werden Pakete lokal per AES-256-GCM verschlüsselt.", "При включении шифрования пакеты шифруются локально (AES-256-GCM) до загрузки."),
        "dav_url" to tr("WebDAV 地址", "WebDAV URL", "WebDAV URL", "WebDAV-URL", "Адрес WebDAV"),
        "dav_url_hint" to tr("如 https://dav.jianguoyun.com/dav", "e.g. https://cloud.example.com/remote.php/dav/files/user", "例: https://cloud.example.com/dav", "z. B. https://cloud.example.com/dav", "Напр. https://cloud.example.com/dav"),
        "dav_dir" to tr("云端目录名", "Remote Folder", "リモートフォルダ", "Remote-Ordner", "Удалённая папка"),
        "dav_dir_hint" to tr("默认 diceframe-handoff", "Default: diceframe-handoff", "既定: diceframe-handoff", "Standard: diceframe-handoff", "По умолч.: diceframe-handoff"),
        "dav_user" to tr("WebDAV 账号 / 邮箱", "Username / Email", "ユーザー名 / メール", "Benutzername / E-Mail", "Логин / Email"),
        "dav_user_hint" to tr("填写网盘账号", "Enter WebDAV username", "アカウントを入力", "Benutzername eingeben", "Введите имя пользователя"),
        "dav_pw" to tr("WebDAV 应用密码", "App Password", "アプリパスワード", "App-Passwort", "Пароль приложения"),
        "dav_pw_keep" to tr("留空则保持已保存密码不变", "Leave blank to keep saved password", "空欄で保存済みパスワードを維持", "Leer lassen, um Passwort zu behalten", "Оставьте пустым для сохранения текущего"),
        "dav_pw_hint" to tr("填写应用专用密码", "Enter WebDAV password", "パスワードを入力", "Passwort eingeben", "Введите пароль"),
        "dav_enc_check" to tr("启用端到端加密 (AES-256-GCM)", "Enable End-to-End Encryption (AES-256-GCM)", "エンドツーエンド暗号化を有効化 (AES-256-GCM)", "Ende-zu-Ende-Verschlüsselung aktivieren (AES-256-GCM)", "Включить сквозное шифрование (AES-256-GCM)"),
        "dav_pp" to tr("端到端加密口令（PC 与手机须一致）", "Encryption Passphrase (must match PC)", "暗号化パスフレーズ（PCと統一）", "Verschlüsselungs-Passphrase (wie auf PC)", "Кодовая фраза шифрования (как на ПК)"),
        "dav_pp_keep" to tr("留空则保持已保存口令不变", "Leave blank to keep saved passphrase", "空欄で保存済みパスフレーズを維持", "Leer lassen, um Passphrase zu behalten", "Оставьте пустым для сохранения текущей"),
        "dav_pp_hint" to tr("自定义加密口令", "Enter shared secret passphrase", "共通パスフレーズを入力", "Gemeinsame Passphrase eingeben", "Введите общую кодовую фразу"),
        "dav_save" to tr("保存配置", "Save Settings", "設定を保存", "Einstellungen speichern", "Сохранить настройки"),
        "dav_saving" to tr("正在保存 WebDAV 配置…", "Saving WebDAV settings…", "WebDAV設定を保存中…", "WebDAV-Einstellungen werden gespeichert…", "Сохранение настроек WebDAV…"),
        "dav_saved" to tr("WebDAV 配置已保存", "WebDAV settings saved", "WebDAV設定を保存しました", "WebDAV-Einstellungen gespeichert", "Настройки WebDAV сохранены"),
        "dav_comparing" to tr("正在读取 WebDAV 云端目录并比对…", "Reading WebDAV index and comparing…", "WebDAVクラウドを読み込んで比較中…", "Lese WebDAV-Index und vergleiche…", "Чтение и сравнение с WebDAV…"),
        "dav_empty" to tr("手机与云端目前都没有对局记录。", "No campaigns found locally or on WebDAV.", "端末・クラウドともにセッションがありません。", "Weder lokal noch auf WebDAV Kampagnen gefunden.", "Кампании не найдены ни локально, ни в WebDAV."),
        "dav_cmp_title" to tr("WebDAV 云端对局对比", "WebDAV Campaign Comparison", "WebDAV クラウド比較", "WebDAV-Kampagnenvergleich", "Сравнение с WebDAV"),
        "dav_cmp_sub" to tr("点击对局即可上传本机进度或拉取云端加密快照", "Tap a campaign to upload local progress or pull from cloud", "セッションを選択してアップロードまたは取得", "Antippen zum Hochladen oder Laden aus der Cloud", "Нажмите для отправки или загрузки снимка"),
        "dav_back" to tr("返回 WebDAV 菜单", "Back to WebDAV", "WebDAVメニューへ戻る", "Zurück zu WebDAV", "Назад к WebDAV"),
        "dav_push_btn" to tr("上传手机进度到云端", "Upload Phone Progress to Cloud", "スマホの進行をクラウドへアップロード", "Fortschritt in Cloud hochladen", "Загрузить прогресс в облако"),
        "dav_push_sub" to tr("打包存档与长期记忆，按配置加密后上传至 WebDAV", "Bundle save & memories and upload to WebDAV", "セーブと記憶を暗号化してWebDAVへ送信", "Spielstand & Erinnerungen verpacken und hochladen", "Упаковать сохранения и память и отправить в WebDAV"),
        "dav_push_badge" to tr("上传", "Upload", "送信", "Upload", "Выгрузить"),
        "dav_pull_btn" to tr("从云端拉取到手机", "Pull Cloud Snapshot to Phone", "クラウドからスマホへ取得", "Cloud-Snapshot auf Handy laden", "Скачать снимок из облака"),
        "dav_pull_sub" to tr("下载并解密云端快照恢复到本机（覆盖前自动备份）", "Download, decrypt & restore locally (auto-backup before overwrite)", "復号して端末へ復元（上書き前に自動バックアップ）", "Herunterladen, entschlüsseln & wiederherstellen (mit Backup)", "Скачать, расшифровать и восстановить (с бэкапом)"),
        "dav_pushing" to tr("正在加密并上传到 WebDAV…", "Encrypting & uploading to WebDAV…", "暗号化してWebDAVへアップロード中…", "Verschlüssele & lade auf WebDAV hoch…", "Шифрование и отправка в WebDAV…"),
        "dav_pulling" to tr("正在从 WebDAV 下载解密并恢复…", "Downloading & decrypting from WebDAV…", "WebDAVからダウンロード・復号中…", "Lade & entschlüssle von WebDAV…", "Загрузка и расшифровка из WebDAV…"),
        "dav_failed" to tr("WebDAV 同步失败", "WebDAV Sync Failed", "WebDAV同期失敗", "WebDAV-Sync fehlgeschlagen", "Ошибка WebDAV-синхронизации"),
        "dav_pushed_ok" to tr("已上传到 WebDAV 云端！", "Uploaded to WebDAV successfully!", "WebDAVへアップロードしました！", "Erfolgreich auf WebDAV hochgeladen!", "Успешно загружено в WebDAV!"),
        "dav_pulled_ok" to tr("已从 WebDAV 恢复到手机！", "Restored from WebDAV successfully!", "WebDAVから復元しました！", "Erfolgreich von WebDAV wiederhergestellt!", "Успешно восстановлено из WebDAV!"),
        "dav_done" to tr("WebDAV 接力完成", "WebDAV Handoff Complete", "WebDAV同期完了", "WebDAV-Sync abgeschlossen", "WebDAV-обмен завершён"),

        // Local catalog & conflict resolution
        "cat_scanning" to tr("正在扫描本机对局…", "Scanning local campaigns…", "ローカルセッションをスキャン中…", "Scanne lokale Kampagnen…", "Сканирование локальных кампаний…"),
        "cat_title" to tr("本机可接力对局 (%d)", "Local Campaigns (%d)", "ローカルセッション (%d)", "Lokale Kampagnen (%d)", "Локальные кампании (%d)"),
        "cat_instance" to tr("实例 ID：%s", "Instance ID: %s", "インスタンスID: %s", "Instanz-ID: %s", "ID экземпляра: %s"),
        "cat_uninit" to tr("(未初始化)", "(uninitialized)", "(未初期化)", "(nicht initialisiert)", "(не инициализирован)"),
        "cat_empty" to tr("本机暂无活跃对局。", "No active local campaigns.", "アクティブなセッションはありません。", "Keine aktiven lokalen Kampagnen.", "Нет активных локальных кампаний."),
        "cat_round_mem" to tr("回合：R%d · 记忆：%d 条", "Round: R%d · Memories: %d", "ラウンド: R%d · 記憶: %d件", "Runde: R%d · Erinnerungen: %d", "Раунд: R%d · Память: %d"),
        "cat_last_sync" to tr("上次同步：%s", "Last synced: %s", "最終同期: %s", "Zuletzt synchronisiert: %s", "Последняя синхр.: %s"),

        "conflict_title" to tr("检测到双端分叉冲突", "Sync Conflict Detected", "同期の競合を検出", "Synchronisationskonflikt", "Обнаружен конфликт версий"),
        "conflict_intro" to tr("检测到两端自从上次同步以来均产生了新进度，系统已拦截自动覆盖以防数据丢失。\n\n", "Both devices have new progress since the last sync. Automatic overwrite was blocked to prevent data loss.\n\n", "前回の同期以降、双方で進行が分岐しているため自動上書きを停止しました。\n\n", "Beide Geräte haben neuen Fortschritt seit dem letzten Sync. Automatisches Überschreiben wurde blockiert.\n\n", "На обоих устройствах есть новые изменения с прошлой синхронизации. Автозамена заблокирована.\n\n"),
        "conflict_local_row" to tr("本地：第 %d 回合（记忆 %d 条）\n", "Local: Round %d (%d memories)\n", "ローカル: 第%dラウンド（記憶 %d件）\n", "Lokal: Runde %d (%d Erinnerungen)\n", "Локально: раунд %d (память: %d)\n"),
        "conflict_remote_row" to tr("对方：第 %d 回合（记忆 %d 条）\n", "Remote: Round %d (%d memories)\n", "相手側: 第%dラウンド（記憶 %d件）\n", "Remote: Runde %d (%d Erinnerungen)\n", "Удалённо: раунд %d (память: %d)\n"),
        "conflict_backup_tip" to tr("\n选择「覆盖%s」前，系统会自动把被覆盖方完整备份到 handoff_backups/ 目录。", "\nBefore overwriting %s, a full backup is automatically saved to handoff_backups/.", "\n「%sを上書き」を選ぶと、上書き前に handoff_backups/ へ自動バックアップされます。", "\nVor dem Überschreiben von %s wird automatisch ein Backup in handoff_backups/ angelegt.", "\nПеред заменой (%s) автоматически создастся резервная копия в handoff_backups/."),
        "conflict_overwrite" to tr("覆盖%s（自动先备份）", "Overwrite %s (Auto-Backup)", "%sを上書き（自動バックアップ）", "%s überschreiben (mit Backup)", "Заменить %s (с бэкапом)"),
        "conflict_copy" to tr("另存为新局（保留两份）", "Save as Separate Copy", "別セッションとして複製保存", "Als separate Kopie speichern", "Сохранить как отдельную копию"),

        // Comparison row & status badges
        "label_pc" to tr("电脑", "PC", "PC", "PC", "ПК"),
        "label_phone" to tr("手机", "Phone", "スマホ", "Handy", "Телефон"),
        "label_cloud" to tr("云端", "Cloud", "クラウド", "Cloud", "Облако"),
        "label_cloud_snap" to tr("云端快照", "Cloud Snapshot", "クラウドスナップショット", "Cloud-Snapshot", "Облачный снимок"),
        "label_phone_local" to tr("手机本地", "Local Phone", "スマホ端末", "Lokales Handy", "Локальный телефон"),
        "row_has" to tr("%s R%d · 记忆%d", "%s R%d · %d mem", "%s R%d · 記憶%d", "%s R%d · %d Erinn.", "%s R%d · пам.%d"),
        "row_none" to tr("%s 无", "%s —", "%s なし", "%s —", "%s —"),
        "st_up_to_date" to tr("已同步", "Synced", "同期済み", "Aktuell", "Синхр."),
        "st_local_newer" to tr("手机较新", "Phone Newer", "スマホが新しい", "Handy neuer", "Новее на тел."),
        "st_remote_newer" to tr("%s较新", "%s Newer", "%sが新しい", "%s neuer", "Новее (%s)"),
        "st_local_only" to tr("仅手机有", "Phone Only", "スマホのみ", "Nur Handy", "Только тел."),
        "st_remote_only" to tr("仅%s有", "%s Only", "%sのみ", "Nur %s", "Только %s"),
        "st_conflict" to tr("分叉冲突", "Conflict", "競合", "Konflikt", "Конфликт"),
        "local_not_ready" to tr("本地引擎未就绪", "Local engine not ready", "ローカルエンジン未準備", "Lokale Engine nicht bereit", "Локальный движок не готов"),
    )
}
