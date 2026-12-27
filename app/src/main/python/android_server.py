"""Embedded DiceFrame aiohttp server controller for Android (Chaquopy).

This module composes DiceFrame's existing ``src.webui.*`` building blocks without
importing top-level ``web_server.py`` (which performs module-global bootstrap and
relies on main-thread signals / ``os.execv``).

Security & UX:
- Generates/persists a high-entropy loopback owner password inside Android's
  private ``data_dir`` on first run (if no password is configured yet) so other
  apps on the device cannot access ``127.0.0.1:<port>``.
- Exposes a one-time loopback bootstrap route ``/__android_bootstrap?ticket=...``
  that writes ``trpg_access_token`` into WebView's ``localStorage`` for this
  origin and redirects to ``/``, giving users a seamless zero-password-prompt
  first launch without leaking the token into logs or long-lived URLs.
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
import traceback
from typing import Any


_LOG_BUFFER: deque[str] = deque(maxlen=400)
_LOG_LOCK = threading.Lock()
_LOG_HANDLER_INSTALLED = False

_BOOTSTRAP_PATH = "/__android_bootstrap"
_LOCAL_TOKEN_FILENAME = ".android_local_owner_token"
_OS_LINK_PATCHED = False
_OS_LINK_LOCK = threading.Lock()


def _install_android_os_link_fallback(logger: logging.Logger) -> None:
    """Fallback for Android SELinux domains where hard-linking (os.link) is denied.

    DiceFrame's ``ServerIdentityStore._create`` writes a private temporary file,
    fsyncs it, and calls ``os.link(temp, target)`` to publish atomically without
    clobbering an existing file. Android 9+ SELinux denies ``link()`` with EACCES
    (``PermissionError``). When that happens, preserve the exclusive-create
    semantics by raising ``FileExistsError`` if ``dst`` already exists and
    otherwise publishing atomically via ``os.replace(src, dst)``.
    """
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

    def start(
        self,
        app_root: str,
        data_dir: str,
        *,
        bind_host: str = "127.0.0.1",
        port: int = 0,
        disable_ui_auto_update: bool = True,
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
            self._bootstrap_tickets.clear()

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

    def _configure_environment(
        self,
        root_path: Path,
        data_path: Path,
        bind_host: str,
        port: int,
        disable_ui_auto_update: bool,
    ) -> dict[str, str]:
        env = dict(os.environ)
        env["TRPG_DATA_DIR"] = str(data_path)
        env["TRPG_WEB_HOST"] = bind_host
        env["TRPG_WEB_HOSTS"] = bind_host
        env["TRPG_WEB_PORT"] = str(port)
        env["TRPG_WEB_HTTPS"] = "0"
        env["TRPG_OPEN_BROWSER"] = "0"
        env["TRPG_EMBEDDED_MOBILE"] = "1"
        env["TRPG_ACCESS_TOKEN"] = self._local_token
        if disable_ui_auto_update:
            env["TRPG_UI_AUTO_UPDATE"] = "0"
        for key in (
            "TRPG_DATA_DIR",
            "TRPG_WEB_HOST",
            "TRPG_WEB_HOSTS",
            "TRPG_WEB_PORT",
            "TRPG_WEB_HTTPS",
            "TRPG_OPEN_BROWSER",
            "TRPG_EMBEDDED_MOBILE",
            "TRPG_ACCESS_TOKEN",
            "TRPG_UI_AUTO_UPDATE",
        ):
            if key in env:
                os.environ[key] = env[key]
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
                "<body style='background:#0f172a;color:#e2e8f0;font-family:sans-serif;"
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

        async def _attach_actions(application: web.Application) -> None:
            config_controller.attach_agent_actions(application, application["api"])

        app.on_startup.append(_attach_actions)

        runner = web.AppRunner(app, access_log=None)
        await runner.setup()
        try:
            site = web.TCPSite(runner, host=bind_host, port=requested_port)
            await site.start()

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
            logger.info("Embedded DiceFrame server listening on %s (version=%s)", url, __version__)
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
    port: int = 0,
    disable_ui_auto_update: bool = True,
) -> str:
    """Chaquopy entry point: starts embedded server and returns JSON status."""
    status = _SERVER.start(
        app_root=app_root,
        data_dir=data_dir,
        bind_host=bind_host,
        port=int(port),
        disable_ui_auto_update=bool(disable_ui_auto_update),
    )
    return json.dumps(status, ensure_ascii=False)


def stop_server(timeout_sec: float = 10.0) -> bool:
    """Chaquopy entry point: gracefully stops the embedded server."""
    return _SERVER.stop(timeout_sec=float(timeout_sec))


def mint_bootstrap_url() -> str:
    """Chaquopy entry point: mint a fresh one-time login bootstrap URL."""
    return _SERVER.mint_bootstrap_url()


def get_status() -> str:
    """Chaquopy entry point: returns JSON status snapshot."""
    return json.dumps(_SERVER.status_dict(), ensure_ascii=False)


def get_recent_logs(max_lines: int = 200) -> str:
    """Chaquopy entry point: returns recent captured Python logs."""
    limit = max(1, min(int(max_lines), 400))
    with _LOG_LOCK:
        lines = list(_LOG_BUFFER)[-limit:]
    return "\n".join(lines)
