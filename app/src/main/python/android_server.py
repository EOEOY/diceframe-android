"""Embedded DiceFrame aiohttp server controller for Android (Chaquopy).

Composes DiceFrame's existing ``src.webui.*`` modules in a dedicated background
thread without importing desktop ``web_server.py``.

Key Android runtime guarantees:
- **Stable loopback port** (default preferred ``18765``, fallback ``18766..18775``,
  then ephemeral): keeps the WebView origin constant across restarts so
  ``localStorage`` (language choice, onboarding tutorial completion, local card
  vault, theme) persists permanently instead of resetting on every cold launch.
- **Synchronous ES2024 HTML polyfill injection**: injects ``Promise.withResolvers``,
  ``Object.groupBy``, ``Map.groupBy``, ``Array.prototype.toSorted/toReversed/with/
  findLast/findLastIndex`` at the top of ``<head>`` on served HTML pages so older
  Android System WebViews (Chromium 114-118) run ``frontend-v3`` and WebRTC peer
  connect (``trystero``) without syntax/API errors.
- **Android SELinux ``os.link`` fallback**: preserves exclusive-create semantics
  for ``ServerIdentityStore`` when Android 9+ SELinux denies hard-linking.
- **PC updater / SIGINT isolation**: intercepts desktop ``/api/system/update/*``
  and ``/api/system/restart`` routes, tagging responses with
  ``platform_channel="android-apk"`` and preventing accidental PC zip downloads
  or ``SIGINT`` process termination.
- **One-time loopback auto-auth**: ``/__android_bootstrap?ticket=...`` writes the
  per-device loopback password into WebView ``localStorage`` without prompting on
  first launch while keeping ``127.0.0.1`` protected from other apps.
"""

from __future__ import annotations

import asyncio
from collections import deque
from dataclasses import replace
import hmac
import json
import logging
import os
from pathlib import Path
import secrets
import sys
import threading
import time
import traceback
from typing import Any


_LOG_BUFFER: deque[str] = deque(maxlen=400)
_LOG_LOCK = threading.Lock()
_LOG_HANDLER_INSTALLED = False

_BOOTSTRAP_PATH = "/__android_bootstrap"
_LOCAL_TOKEN_FILENAME = ".android_local_owner_token"
_OS_LINK_PATCHED = False
_OS_LINK_LOCK = threading.Lock()

PREFERRED_PORT_START = 18765
PREFERRED_PORT_END = 18775

# Lightweight ES2023/ES2024 polyfills + immersive system bar theme color bridge for Android WebView.
_WEBVIEW_POLYFILL_SCRIPT = (
    "<script data-df-android-polyfill=\"1\">"
    "(function(){"
    "if(typeof Promise.withResolvers!=='function'){"
    "Promise.withResolvers=function(){"
    "var r,j,p=new Promise(function(res,rej){r=res;j=rej;});"
    "return{promise:p,resolve:r,reject:j};};}"
    "if(typeof Object.groupBy!=='function'){"
    "Object.groupBy=function(items,cb){var o=Object.create(null),i=0;"
    "for(var x of items){var k=cb(x,i++);(o[k]||(o[k]=[])).push(x);}return o;};}"
    "if(typeof Map.groupBy!=='function'){"
    "Map.groupBy=function(items,cb){var m=new Map(),i=0;"
    "for(var x of items){var k=cb(x,i++);var a=m.get(k);if(!a){a=[];m.set(k,a);}a.push(x);}return m;};}"
    "if(!Array.prototype.toSorted){Array.prototype.toSorted=function(fn){return this.slice().sort(fn);};}"
    "if(!Array.prototype.toReversed){Array.prototype.toReversed=function(){return this.slice().reverse();};}"
    "if(!Array.prototype.with){Array.prototype.with=function(i,v){var a=this.slice();var idx=i<0?a.length+i:i;"
    "if(idx<0||idx>=a.length)throw new RangeError('Invalid index');a[idx]=v;return a;};}"
    "if(!Array.prototype.findLast){Array.prototype.findLast=function(fn,t){for(var i=this.length-1;i>=0;i--){"
    "if(fn.call(t,this[i],i,this))return this[i];}return undefined;};}"
    "if(!Array.prototype.findLastIndex){Array.prototype.findLastIndex=function(fn,t){for(var i=this.length-1;i>=0;i--){"
    "if(fn.call(t,this[i],i,this))return i;}return -1;};}"
    "function _dfSyncBars(){"
    "try{var b=window.__DF_ANDROID__;if(!b)return;"
    "var useMsg=typeof b.postMessage==='function';var useLegacy=typeof b.syncSystemBars==='function';"
    "if(!useMsg&&!useLegacy)return;"
    "var cs=getComputedStyle(document.documentElement);"
    "var raw=(cs.getPropertyValue('--bg-canvas')||'').trim();"
    "if(!raw&&document.body)raw=getComputedStyle(document.body).backgroundColor||'';"
    "var probe=document.createElement('span');probe.style.color=raw||'#120F0C';probe.style.display='none';"
    "if(document.body){document.body.appendChild(probe);var rgb=getComputedStyle(probe).color;document.body.removeChild(probe);}"
    "else{var rgb='';}"
    "var m=rgb.match(/rgba?\\((\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)/);"
    "if(!m)return;"
    "var r=+m[1],g=+m[2],bl=+m[3];"
    "var hex='#'+[r,g,bl].map(function(v){return v.toString(16).padStart(2,'0');}).join('');"
    "var lum=(0.299*r+0.587*g+0.114*bl)/255;"
    "if(useMsg)b.postMessage(JSON.stringify({method:'syncSystemBars',params:{bgHex:hex,isLight:lum>0.55}}));"
    "else b.syncSystemBars(hex,lum>0.55);}catch(e){}}"
    "function _dfSyncLocale(){"
    "try{var b=window.__DF_ANDROID__;if(!b)return;"
    "var useMsg=typeof b.postMessage==='function';var useLegacy=typeof b.syncLocale==='function';"
    "if(!useMsg&&!useLegacy)return;"
    "var lang=(document.documentElement&&document.documentElement.lang)||localStorage.getItem('diceframe_locale')||localStorage.getItem('trpg_locale')||'';"
    "if(!lang)return;"
    "if(useMsg)b.postMessage(JSON.stringify({method:'syncLocale',params:{locale:String(lang)}}));"
    "else b.syncLocale(String(lang));}catch(e){}}"
    "var _dfBarT=null;function _dfScheduleSync(){clearTimeout(_dfBarT);_dfBarT=setTimeout(function(){_dfSyncBars();_dfSyncLocale();},60);}"
    "if(typeof window!=='undefined'){"
    "document.addEventListener('DOMContentLoaded',function(){"
    "_dfSyncBars();_dfSyncLocale();"
    "try{new MutationObserver(_dfScheduleSync).observe(document.documentElement,{attributes:true,attributeFilter:['class','data-theme','data-skin','style','lang']});}catch(e){}"
    "});"
    "window.addEventListener('load',_dfScheduleSync);"
    "}"
    "})();</script>"
)

_ANDROID_MANIFEST_MIRRORS = (
    "https://github.com/{repo}/releases/latest/download/android-manifest.json",
    "https://ghfast.top/https://github.com/{repo}/releases/latest/download/android-manifest.json",
    "https://gh-proxy.com/https://github.com/{repo}/releases/latest/download/android-manifest.json",
)


def _install_android_os_link_fallback(logger: logging.Logger) -> None:
    """Fallback for Android SELinux domains where hard-linking (os.link) is denied."""
    global _OS_LINK_PATCHED
    if _OS_LINK_PATCHED:
        return
    original_link = os.link

    def _safe_link(src, dst, *args, **kwargs):  # type: ignore[no-untyped-def]
        try:
            return original_link(src, dst, *args, **kwargs)
        except PermissionError:
            with _OS_LINK_LOCK:
                dst_path = Path(os.fspath(dst))
                if dst_path.exists():
                    raise FileExistsError(17, "File exists", os.fspath(dst)) from None
                os.replace(src, dst)
                logger.debug("os.link denied by SELinux; atomically published %s via os.replace", dst_path.name)

    os.link = _safe_link  # type: ignore[assignment]
    _OS_LINK_PATCHED = True


class _RingBufferLogHandler(logging.Handler):
    def emit(self, record: logging.LogRecord) -> None:
        try:
            msg = self.format(record)
        except Exception:
            msg = record.getMessage()
        with _LOG_LOCK:
            _LOG_BUFFER.append(msg)


def _install_log_capture() -> logging.Logger:
    global _LOG_HANDLER_INSTALLED
    root_logger = logging.getLogger()
    if not _LOG_HANDLER_INSTALLED:
        handler = _RingBufferLogHandler()
        handler.setFormatter(
            logging.Formatter("%(asctime)s %(levelname)-7s [%(name)s] %(message)s", "%H:%M:%S")
        )
        root_logger.addHandler(handler)
        if root_logger.level == logging.NOTSET or root_logger.level > logging.INFO:
            root_logger.setLevel(logging.INFO)
        _LOG_HANDLER_INSTALLED = True
    return logging.getLogger("trpg.android")


def _ensure_local_owner_token(data_path: Path) -> str:
    """Return a persistent per-device owner token for local loopback auth."""
    token_file = data_path / _LOCAL_TOKEN_FILENAME
    try:
        existing = token_file.read_text(encoding="utf-8").strip()
        if len(existing) >= 16:
            return existing
    except OSError:
        pass
    token = secrets.token_urlsafe(24)
    tmp = token_file.with_suffix(".tmp")
    tmp.write_text(token, encoding="utf-8")
    os.replace(tmp, token_file)
    try:
        os.chmod(token_file, 0o600)
    except OSError:
        pass
    return token


def _inject_polyfill_into_html(html: str) -> str:
    if 'data-df-android-polyfill="1"' in html:
        return html
    lower = html.lower()
    head_idx = lower.find("<head")
    if head_idx != -1:
        close_bracket = html.find(">", head_idx)
        if close_bracket != -1:
            return html[: close_bracket + 1] + _WEBVIEW_POLYFILL_SCRIPT + html[close_bracket + 1 :]
    return _WEBVIEW_POLYFILL_SCRIPT + html


class EmbeddedDiceFrameServer:
    """Thread-safe embedded server runner for Android / single-process hosts."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._thread: threading.Thread | None = None
        self._loop: asyncio.AbstractEventLoop | None = None
        self._stop_event: asyncio.Event | None = None
        self._ready_event = threading.Event()
        self._state: str = "stopped"
        self._url: str = ""
        self._bootstrap_url: str = ""
        self._port: int = 0
        self._version: str = ""
        self._error: str = ""
        self._local_token: str = ""
        self._bootstrap_tickets: set[str] = set()
        self._android_version_code: int = 0
        self._android_version_name: str = ""
        self._update_repo: str = ""
        self._restart_requested: bool = False
        self._cached_manifest: dict[str, Any] | None = None
        self._cached_manifest_at: float = 0.0

    def start(
        self,
        app_root: str,
        data_dir: str,
        *,
        bind_host: str = "127.0.0.1",
        port: int = -1,
        disable_ui_auto_update: bool = True,
        android_version_code: int = 0,
        android_version_name: str = "",
        update_repo: str = "",
        startup_timeout_sec: float = 90.0,
    ) -> dict[str, Any]:
        logger = _install_log_capture()
        _install_android_os_link_fallback(logger)
        with self._lock:
            if self._thread is not None and self._thread.is_alive():
                if self._state == "ready":
                    return self._mint_ready_status_locked()
                raise RuntimeError(f"Server thread already active in state={self._state}")

            self._ready_event.clear()
            self._state = "starting"
            self._url = ""
            self._bootstrap_url = ""
            self._port = 0
            self._error = ""
            self._restart_requested = False
            self._bootstrap_tickets.clear()
            self._android_version_code = int(android_version_code)
            self._android_version_name = str(android_version_name or "")
            self._update_repo = str(update_repo or "")

            root_path = Path(app_root).resolve()
            data_path = Path(data_dir).resolve()
            data_path.mkdir(parents=True, exist_ok=True)
            self._local_token = _ensure_local_owner_token(data_path)

            self._thread = threading.Thread(
                target=self._run_thread,
                name="diceframe-server",
                args=(root_path, data_path, bind_host, int(port), bool(disable_ui_auto_update), logger),
                daemon=True,
            )
            self._thread.start()

        if not self._ready_event.wait(timeout=startup_timeout_sec):
            raise TimeoutError(f"DiceFrame server did not become ready within {startup_timeout_sec}s")

        with self._lock:
            if self._state != "ready":
                raise RuntimeError(self._error or "DiceFrame server failed to start")
            return self._mint_ready_status_locked()

    def stop(self, timeout_sec: float = 10.0) -> bool:
        with self._lock:
            loop = self._loop
            stop_event = self._stop_event
            thread = self._thread

        if loop is not None and stop_event is not None and not loop.is_closed():
            try:
                loop.call_soon_threadsafe(stop_event.set)
            except RuntimeError:
                pass

        if thread is not None and thread.is_alive():
            thread.join(timeout=timeout_sec)

        with self._lock:
            alive = bool(self._thread and self._thread.is_alive())
            if not alive:
                self._thread = None
                self._loop = None
                self._stop_event = None
                self._state = "stopped"
                self._url = ""
                self._bootstrap_url = ""
                self._port = 0
                self._bootstrap_tickets.clear()
            return not alive

    def mint_bootstrap_url(self) -> str:
        """Mint a fresh one-time bootstrap URL when WebView reloads."""
        with self._lock:
            if self._state != "ready" or not self._url:
                return ""
            ticket = secrets.token_urlsafe(24)
            self._bootstrap_tickets.add(ticket)
            return f"{self._url}{_BOOTSTRAP_PATH}?ticket={ticket}"

    def _mint_ready_status_locked(self) -> dict[str, Any]:
        ticket = secrets.token_urlsafe(24)
        self._bootstrap_tickets.add(ticket)
        self._bootstrap_url = f"{self._url}{_BOOTSTRAP_PATH}?ticket={ticket}"
        return {
            "ok": True,
            "state": self._state,
            "url": self._url,
            "bootstrap_url": self._bootstrap_url,
            "port": self._port,
            "version": self._version,
            "error": "",
        }

    def status_dict(self) -> dict[str, Any]:
        with self._lock:
            return {
                "ok": self._state == "ready",
                "state": self._state,
                "url": self._url,
                "bootstrap_url": self._bootstrap_url,
                "port": self._port,
                "version": self._version,
                "error": self._error,
                "restart_requested": self._restart_requested,
            }

    def _consume_ticket(self, candidate: str) -> bool:
        if not candidate:
            return False
        with self._lock:
            for existing in list(self._bootstrap_tickets):
                if hmac.compare_digest(existing, candidate):
                    self._bootstrap_tickets.discard(existing)
                    return True
        return False

    def _candidate_ports(self, requested_port: int) -> list[int]:
        if requested_port == 0:
            return [0]
        if requested_port > 0:
            return [requested_port, *range(PREFERRED_PORT_START, PREFERRED_PORT_END + 1), 0]
        # Default (-1): stick to stable port 18765 so WebView localStorage persists across restarts
        return [*range(PREFERRED_PORT_START, PREFERRED_PORT_END + 1), 0]

    def _configure_environment(
        self,
        root_path: Path,
        data_path: Path,
        bind_host: str,
        port_hint: int,
        disable_ui_auto_update: bool,
    ) -> dict[str, str]:
        env = dict(os.environ)
        env["TRPG_DATA_DIR"] = str(data_path)
        env["TRPG_WEB_HOST"] = bind_host
        env["TRPG_WEB_HOSTS"] = bind_host
        env["TRPG_WEB_PORT"] = str(port_hint if port_hint > 0 else PREFERRED_PORT_START)
        env["TRPG_WEB_HTTPS"] = "0"
        env["TRPG_OPEN_BROWSER"] = "0"
        env["TRPG_EMBEDDED_MOBILE"] = "1"
        env["TRPG_RUNTIME_PROFILE"] = "embedded_mobile"
        env["TRPG_ACCESS_TOKEN"] = self._local_token
        if disable_ui_auto_update:
            env["TRPG_UI_AUTO_UPDATE"] = "0"
        else:
            env.pop("TRPG_UI_AUTO_UPDATE", None)
        for key in (
            "TRPG_DATA_DIR",
            "TRPG_WEB_HOST",
            "TRPG_WEB_HOSTS",
            "TRPG_WEB_PORT",
            "TRPG_WEB_HTTPS",
            "TRPG_OPEN_BROWSER",
            "TRPG_EMBEDDED_MOBILE",
            "TRPG_RUNTIME_PROFILE",
            "TRPG_ACCESS_TOKEN",
            "TRPG_UI_AUTO_UPDATE",
        ):
            if key in env:
                os.environ[key] = env[key]
            else:
                os.environ.pop(key, None)
        root_str = str(root_path)
        if root_str in sys.path:
            sys.path.remove(root_str)
        sys.path.insert(0, root_str)
        try:
            os.chdir(root_str)
        except OSError:
            pass
        return env

    def _run_thread(
        self,
        root_path: Path,
        data_path: Path,
        bind_host: str,
        port: int,
        disable_ui_auto_update: bool,
        logger: logging.Logger,
    ) -> None:
        loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)
        try:
            env = self._configure_environment(
                root_path, data_path, bind_host, port, disable_ui_auto_update
            )
            loop.run_until_complete(
                self._serve(loop, root_path, data_path, bind_host, port, env, logger)
            )
        except Exception as exc:
            tb = traceback.format_exc()
            logger.error("Embedded DiceFrame server crashed:\n%s", tb)
            with self._lock:
                self._state = "error"
                self._error = f"{exc.__class__.__name__}: {exc}\n{tb}"
            self._ready_event.set()
        finally:
            try:
                pending = asyncio.all_tasks(loop)
                for task in pending:
                    task.cancel()
                if pending:
                    loop.run_until_complete(asyncio.gather(*pending, return_exceptions=True))
                loop.run_until_complete(loop.shutdown_asyncgens())
            except Exception:
                pass
            loop.close()
            with self._lock:
                if self._state != "error":
                    self._state = "stopped"
                self._loop = None
                self._stop_event = None

    async def _serve(
        self,
        loop: asyncio.AbstractEventLoop,
        root_path: Path,
        data_path: Path,
        bind_host: str,
        requested_port: int,
        env: dict[str, str],
        logger: logging.Logger,
    ) -> None:
        from aiohttp import web
        from src.asr import AsrService
        from src.common_factory import TRPGSubsystems, create_trpg_subsystems
        from src.imagegen import ImageGenerationService
        from src.runtime_asyncio import install_runtime_exception_handler
        from src.runtime_logging import configure_runtime_logging
        from src.tts import SpeechService
        from src.version import MIN_CLIENT_VERSION, __version__
        from src.webui.access_control import WebAccessControl
        from src.webui.api import WebAPI
        from src.webui.application import ApplicationDependencies, create_app
        from src.webui.bootstrap import BootstrapDependencies, BootstrapPaths, WebUIBootstrap
        from src.webui.composition import (
            RuntimeComposition,
            RuntimeFactories,
            RuntimePaths as CompositionPaths,
        )
        from src.webui.config_controller import ConfigController, ConfigControllerDependencies
        from src.webui.host_credentials import HostCredentials
        from src.webui.runtime_config import ConfigStore, RuntimePaths

        install_runtime_exception_handler(loop)

        runtime_paths = RuntimePaths.from_root(root_path, env)
        runtime_paths.data_dir.mkdir(parents=True, exist_ok=True)
        try:
            configure_runtime_logging(runtime_paths.config_file.parent)
        except Exception:
            logger.exception("configure_runtime_logging failed; continuing with in-memory capture")

        config_store = ConfigStore(runtime_paths, env, logger=logger)
        runtime_config = config_store.load()
        state = runtime_config.state
        transport = runtime_config.transport

        def save_config() -> None:
            config_store.save(state)

        def host_credentials() -> HostCredentials:
            return HostCredentials(
                state=state,
                data_dir=runtime_paths.config_file.parent,
                plugin_data_dir=runtime_paths.data_dir,
                access_token_file=runtime_paths.access_token_file,
                environ=env,
                save_config=save_config,
                logger=logger,
            )

        def runtime_composition() -> RuntimeComposition:
            return RuntimeComposition(
                paths=CompositionPaths(
                    data_dir=runtime_paths.data_dir,
                    prompts_dir=runtime_paths.prompts_dir,
                    rules_dir=runtime_paths.rules_dir,
                    worlds_dir=runtime_paths.worlds_dir,
                    adventures_dir=runtime_paths.adventures_dir,
                ),
                state=state,
                save_config=save_config,
                factories=RuntimeFactories(
                    create_subsystems=create_trpg_subsystems,
                    create_web_api=WebAPI,
                    create_speech=SpeechService,
                    create_asr=AsrService,
                    create_imagegen=ImageGenerationService,
                ),
            )

        def build_subsystems(
            reuse: TRPGSubsystems | None = None,
            config: dict | None = None,
            *,
            verified_local_embedding=None,
        ) -> TRPGSubsystems:
            return runtime_composition().build_subsystems(
                reuse=reuse,
                config=config,
                verified_local_embedding=verified_local_embedding,
            )

        def make_api(
            subsystems: TRPGSubsystems,
            plugin_host=None,
            config: dict | None = None,
            hub_client=None,
        ) -> WebAPI:
            return runtime_composition().make_api(
                subsystems,
                plugin_host=plugin_host,
                config=config,
                hub_client=hub_client,
            )

        def activate_api_runtime(subsystems: TRPGSubsystems, api: WebAPI) -> None:
            RuntimeComposition.activate_api_runtime(subsystems, api)

        def public_config() -> dict[str, Any]:
            public = config_store.public_view(runtime_config)
            public["server_version"] = __version__
            public["min_client_version"] = MIN_CLIENT_VERSION
            public["embedded_mobile"] = True
            public["platform_channel"] = "android-apk"
            public["android_version_code"] = self._android_version_code
            public["android_version_name"] = self._android_version_name
            public["android_update_repo"] = self._update_repo
            return public

        bootstrap = WebUIBootstrap(
            BootstrapDependencies(
                paths=BootstrapPaths(
                    root=runtime_paths.root,
                    data_dir=runtime_paths.data_dir,
                    builtin_rules_dir=runtime_paths.builtin_rules_dir,
                    builtin_worlds_dir=runtime_paths.builtin_worlds_dir,
                    builtin_adventures_dir=runtime_paths.builtin_adventures_dir,
                    rules_dir=runtime_paths.rules_dir,
                    worlds_dir=runtime_paths.worlds_dir,
                    adventures_dir=runtime_paths.adventures_dir,
                ),
                state=state,
                environ=env,
                transport=transport,
                generation_defaults_migrated=runtime_config.generation_defaults_migrated,
                credentials=host_credentials,
                save_config=save_config,
                build_subsystems=build_subsystems,
                make_api=make_api,
                activate_api_runtime=activate_api_runtime,
            ),
            logger=logger,
        )

        access_control = WebAccessControl(state)
        config_controller = ConfigController(
            ConfigControllerDependencies(
                state=state,
                environ=env,
                cors_env_value=runtime_config.cors_env_value,
                public_config=public_config,
                save_config=save_config,
                ensure_bot_token=lambda: host_credentials().ensure_bot_token(),
                delete_access_token_file=lambda: host_credentials().delete_access_token_file(),
                build_subsystems=build_subsystems,
                make_api=make_api,
                activate_api_runtime=activate_api_runtime,
            ),
            logger=logger,
        )

        app = create_app(
            ApplicationDependencies(
                data_dir=runtime_paths.data_dir,
                host_data_dir=runtime_paths.config_file.parent,
                static_v2_dir=runtime_paths.static_v2_dir,
                cors_origins=runtime_config.cors_origins,
                transport=transport,
                config_state=state,
                save_config=save_config,
                on_startup=bootstrap.on_startup,
                on_cleanup=bootstrap.on_cleanup,
                auth_middleware=access_control.middleware,
                config_get=config_controller.get,
                config_post=config_controller.post,
                bot_token_post=config_controller.bot_token_post,
                provider_models_post=config_controller.provider_models_post,
                test_connection=config_controller.test_connection,
                test_embedding=config_controller.test_embedding,
                activate_local_embedding=config_controller.activate_local_embedding,
                test_proxy=config_controller.test_proxy,
            )
        )

        async def _fetch_android_manifest(force: bool = False, channel: str = "stable") -> dict[str, Any] | None:
            repo = self._update_repo.strip()
            if not repo:
                return None
            want_preview = channel == "preview"
            now = time.monotonic()
            cached = self._cached_manifest
            if (
                not force
                and cached is not None
                and cached.get("_query_channel") == channel
                and (now - self._cached_manifest_at) < 120.0
            ):
                return cached
            import aiohttp

            timeout = aiohttp.ClientTimeout(total=6)
            headers = {"User-Agent": "DiceFrame-Android/1.0"}
            async with aiohttp.ClientSession(timeout=timeout, headers=headers) as session:
                if want_preview:
                    try:
                        async with session.get(f"https://api.github.com/repos/{repo}/releases?per_page=10") as r:
                            if r.status == 200:
                                releases = await r.json(content_type=None)
                                for rel in releases or []:
                                    if not isinstance(rel, dict) or rel.get("draft"):
                                        continue
                                    for asset in rel.get("assets") or []:
                                        if asset.get("name") == "android-manifest.json" and asset.get("browser_download_url"):
                                            async with session.get(asset["browser_download_url"]) as mr:
                                                if mr.status == 200:
                                                    data = await mr.json(content_type=None)
                                                    if isinstance(data, dict) and data.get("version_code"):
                                                        data["_query_channel"] = channel
                                                        self._cached_manifest = data
                                                        self._cached_manifest_at = now
                                                        return data
                    except Exception:
                        pass
                for tmpl in _ANDROID_MANIFEST_MIRRORS:
                    url = tmpl.format(repo=repo)
                    try:
                        async with session.get(url) as r:
                            if r.status == 200:
                                data = await r.json(content_type=None)
                                if isinstance(data, dict) and data.get("version_code"):
                                    data["_query_channel"] = channel
                                    self._cached_manifest = data
                                    self._cached_manifest_at = now
                                    return data
                    except Exception:
                        continue
            return self._cached_manifest

        @web.middleware
        async def _android_runtime_middleware(request: web.Request, handler):
            path = request.path

            # 1. Route updater & SIGINT restart endpoints to Android APK channel.
            if path == "/api/system/update/status":
                return web.json_response(
                    {
                        "ok": True,
                        "state": "idle",
                        "platform_channel": "android-apk",
                        "managed_by_host": True,
                        "can_self_update": False,
                        "install_kind": "android-apk",
                        "current_version": self._android_version_name or __version__,
                        "android_version_code": self._android_version_code,
                        "android_version_name": self._android_version_name,
                        "update_repo": self._update_repo,
                        "self_update": {
                            "supported": True,
                            "mode": "android-apk",
                            "hint": "由 Android 原生更新通道下载并校验 APK 覆盖安装。",
                        },
                        "rollback": {"available": False},
                    },
                    headers={"Cache-Control": "no-store"},
                )

            if path == "/api/system/update/check":
                force = request.query.get("force") in ("1", "true", "yes")
                channel = str(request.query.get("channel") or state.get("update_channel") or "stable").strip().lower()
                if channel not in ("stable", "preview"):
                    channel = "stable"
                manifest = await _fetch_android_manifest(force=force, channel=channel)
                current_label = self._android_version_name or __version__
                latest_code = int((manifest or {}).get("version_code") or 0)
                latest_label = str((manifest or {}).get("version_name") or current_label)
                has_update = bool(manifest and latest_code > self._android_version_code)
                notes = str((manifest or {}).get("notes") or "")
                release_url = str((manifest or {}).get("release_url") or (f"https://github.com/{self._update_repo}/releases" if self._update_repo else ""))
                return web.json_response(
                    {
                        "ok": True,
                        "channel": "android-apk",
                        "platform_channel": "android-apk",
                        "managed_by_host": True,
                        "update_available": has_update,
                        "has_update": has_update,
                        "current_version": current_label,
                        "latest_version": latest_label,
                        "release_notes": notes,
                        "release_url": release_url,
                        "releases_url": f"https://github.com/{self._update_repo}/releases" if self._update_repo else "",
                        "latest": {
                            "version": latest_label,
                            "tag_name": str((manifest or {}).get("tag") or latest_label),
                            "name": latest_label,
                            "body": notes,
                            "html_url": release_url,
                        },
                        "android_version_code": self._android_version_code,
                        "latest_android_version_code": latest_code,
                        "android_version_name": self._android_version_name,
                        "update_repo": self._update_repo,
                    },
                    headers={"Cache-Control": "no-store"},
                )

            if path in (
                "/api/system/update/download",
                "/api/system/update/apply",
                "/api/system/update/rollback",
            ):
                return web.json_response(
                    {
                        "ok": False,
                        "error_code": "android_managed_update",
                        "platform_channel": "android-apk",
                        "error": "Android 端请点击右侧齿轮悬浮球 -> 检查 App 更新进行覆盖升级，不支持桌面压缩包自更新。",
                    },
                    status=400,
                    headers={"Cache-Control": "no-store"},
                )

            if path == "/api/system/restart" and request.method == "POST":
                with self._lock:
                    self._restart_requested = True
                return web.json_response(
                    {
                        "ok": True,
                        "restarting": False,
                        "managed_by_host": True,
                        "platform_channel": "android-apk",
                        "message": "请通过右侧齿轮悬浮球 -> 重启本机引擎完成重启。",
                    },
                    headers={"Cache-Control": "no-store"},
                )

            resp = await handler(request)

            # 2. Inject ES2023/ES2024 polyfills synchronously into served HTML documents
            #    so older Android System WebViews (Chromium < 119) support Promise.withResolvers.
            try:
                if isinstance(resp, web.FileResponse):
                    file_path = Path(getattr(resp, "_path", ""))
                    if file_path.suffix.lower() in (".html", ".htm") and file_path.is_file():
                        raw_html = file_path.read_text(encoding="utf-8")
                        patched = _inject_polyfill_into_html(raw_html)
                        return web.Response(
                            text=patched,
                            status=resp.status,
                            content_type="text/html",
                            charset="utf-8",
                            headers={"Cache-Control": "no-cache"},
                        )
                elif isinstance(resp, web.Response) and resp.content_type == "text/html":
                    text = resp.text
                    if text:
                        resp.text = _inject_polyfill_into_html(text)
            except Exception:
                logger.exception("HTML polyfill injection failed for %s", path)

            return resp

        app.middlewares.insert(0, _android_runtime_middleware)

        async def _android_bootstrap_handler(request: web.Request) -> web.Response:
            remote = str(request.remote or "")
            if remote not in ("127.0.0.1", "::1", "localhost"):
                return web.Response(status=403, text="Forbidden")
            ticket = str(request.query.get("ticket") or "")
            if not self._consume_ticket(ticket):
                return web.Response(status=403, text="Invalid or expired bootstrap ticket")
            token_json = json.dumps(self._local_token)
            html = (
                "<!doctype html><html><head><meta charset='utf-8'><title>DiceFrame</title></head>"
                "<body style='background:#120f0c;color:#e2e8f0;font-family:sans-serif;"
                "display:flex;align-items:center;justify-content:center;height:100vh;margin:0;'>"
                "<script>"
                f"try{{localStorage.setItem('trpg_access_token',{token_json});}}catch(e){{}}"
                "location.replace('/');"
                "</script>"
                "</body></html>"
            )
            return web.Response(
                text=html,
                content_type="text/html",
                headers={"Cache-Control": "no-store"},
            )

        app.router.add_get(_BOOTSTRAP_PATH, _android_bootstrap_handler)

        try:
            from android_handoff_routes import register_android_handoff_if_missing

            register_android_handoff_if_missing(app, data_dir=runtime_paths.data_dir)
        except Exception:
            logger.exception("Failed to mount Android cross-device handoff routes")

        async def _attach_actions(application: web.Application) -> None:
            config_controller.attach_agent_actions(application, application["api"])

        app.on_startup.append(_attach_actions)

        runner = web.AppRunner(app, access_log=None)
        await runner.setup()
        try:
            site = None
            last_err: OSError | None = None
            for candidate in self._candidate_ports(requested_port):
                try:
                    attempt = web.TCPSite(runner, host=bind_host, port=candidate)
                    await attempt.start()
                    site = attempt
                    break
                except OSError as exc:
                    last_err = exc
                    logger.warning("Port %s unavailable (%s); trying next candidate", candidate, exc)

            if site is None:
                raise OSError(f"Failed to bind any loopback port: {last_err}")

            actual_port = requested_port
            sockets = getattr(getattr(site, "_server", None), "sockets", None) or []
            if sockets:
                actual_port = int(sockets[0].getsockname()[1])

            url = f"http://{bind_host}:{actual_port}"
            app["web_transport"] = replace(
                transport,
                endpoint=replace(
                    transport.endpoint,
                    scheme="http",
                    port=actual_port,
                    local_host=bind_host,
                ),
            )

            stop_event = asyncio.Event()
            with self._lock:
                self._loop = loop
                self._stop_event = stop_event
                self._state = "ready"
                self._url = url
                self._port = actual_port
                self._version = __version__
            logger.info(
                "Embedded DiceFrame server listening on %s (core=%s, android=%s/%s)",
                url,
                __version__,
                self._android_version_name or "dev",
                self._android_version_code,
            )
            self._ready_event.set()
            await stop_event.wait()
        finally:
            logger.info("Shutting down embedded DiceFrame server...")
            await runner.cleanup()
            logger.info("Embedded DiceFrame server stopped cleanly.")


_SERVER = EmbeddedDiceFrameServer()


def start_server(
    app_root: str,
    data_dir: str,
    bind_host: str = "127.0.0.1",
    port: int = -1,
    disable_ui_auto_update: bool = True,
    android_version_code: int = 0,
    android_version_name: str = "",
    update_repo: str = "",
) -> str:
    """Chaquopy entry point: starts embedded server and returns JSON status."""
    status = _SERVER.start(
        app_root=app_root,
        data_dir=data_dir,
        bind_host=bind_host,
        port=int(port),
        disable_ui_auto_update=bool(disable_ui_auto_update),
        android_version_code=int(android_version_code),
        android_version_name=str(android_version_name or ""),
        update_repo=str(update_repo or ""),
    )
    return json.dumps(status, ensure_ascii=False)


def stop_server(timeout_sec: float = 10.0) -> bool:
    """Chaquopy entry point: gracefully stops the embedded server."""
    return _SERVER.stop(timeout_sec=float(timeout_sec))


def mint_bootstrap_url() -> str:
    """Chaquopy entry point: mint a fresh one-time login bootstrap URL."""
    return _SERVER.mint_bootstrap_url()


def get_local_auth_token() -> str:
    """Chaquopy entry point: return the loopback owner token for in-process Kotlin UI."""
    with _SERVER._lock:
        return _SERVER._local_token


def reset_ui_bundle(data_dir: str) -> str:
    """Escape hatch: clear external UI bundle pointer so WebUI falls back to built-in static-v3."""
    bundles_dir = Path(data_dir) / "ui_bundles"
    removed: list[str] = []
    for filename in ("active.json", ".remote_cache.json"):
        target = bundles_dir / filename
        if target.exists():
            target.unlink(missing_ok=True)
            removed.append(filename)
    return json.dumps({"ok": True, "removed": removed}, ensure_ascii=False)


def get_status() -> str:
    """Chaquopy entry point: returns JSON status snapshot."""
    return json.dumps(_SERVER.status_dict(), ensure_ascii=False)


def get_recent_logs(max_lines: int = 200) -> str:
    """Chaquopy entry point: returns recent captured Python logs."""
    limit = max(1, min(int(max_lines), 400))
    with _LOG_LOCK:
        lines = list(_LOG_BUFFER)[-limit:]
    return "\n".join(lines)
