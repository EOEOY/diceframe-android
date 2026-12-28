"""Android-side fallback mount for ``/api/sync/handoff/*``.

Automatically mounts the cross-device handoff routes onto the embedded aiohttp
app when the bundled DiceFrame core has not yet merged ``src.webui.routes.handoff``.
Once upstream DiceFrame merges the native routes, ``android_server.py`` detects
the existing ``/api/sync/handoff/catalog`` route and skips this shim cleanly.
"""

from __future__ import annotations

import logging
from pathlib import Path
from typing import Any

from aiohttp import web

from android_handoff_service import (
    MAX_HANDOFF_BYTES,
    HandoffDependencies,
    HandoffError,
    HandoffSyncService,
)

logger = logging.getLogger("trpg.android.handoff")

_SERVICE_KEY = web.AppKey("android_handoff_service", HandoffSyncService)
_DATA_DIR_KEY = web.AppKey("android_handoff_data_dir", Path)
_HOLDER_KEY = web.AppKey("android_handoff_holder", dict)


def _has_native_handoff_routes(app: web.Application) -> bool:
    for resource in app.router.resources():
        info = resource.get_info()
        if info.get("path") == "/api/sync/handoff/catalog":
            return True
    return False


def _owner_denied(request: web.Request) -> web.Response | None:
    from src.webui.routes.auth import ACCESS_PASSWORD_CONFIGURED_KEY

    if request.get("bot_authenticated", False):
        return web.json_response(
            {"ok": False, "error_code": "OWNER_REQUIRED", "error": "handoff sync is owner-only"},
            status=403,
        )
    if request.get(ACCESS_PASSWORD_CONFIGURED_KEY, True) and not request.get("owner_authenticated", False):
        return web.json_response(
            {"ok": False, "error_code": "OWNER_REQUIRED", "error": "handoff sync is owner-only"},
            status=403,
        )
    return None


def _export_memories_compat(api: Any, game_key: str) -> list[dict[str, Any]]:
    if hasattr(api, "export_game_memories"):
        return list(api.export_game_memories(game_key) or [])
    if hasattr(api, "list_memories"):
        res = api.list_memories(game_key, limit=10000, offset=0, viewer_is_gm=True)
        items = res.get("memories") if isinstance(res, dict) else []
        exported: list[dict[str, Any]] = []
        for row in items or []:
            if not isinstance(row, dict):
                continue
            exported.append(
                {
                    "entity": str(row.get("entity") or ""),
                    "relation": str(row.get("relation") or ""),
                    "value": str(row.get("value") or ""),
                    "confidence": float(row.get("confidence", 1.0)),
                    "status": str(row.get("status") or "active"),
                    "source_round": row.get("source_round"),
                    "memory_kind": str(row.get("memory_kind") or "soft"),
                    "source_kind": row.get("source_kind"),
                    "source_id": row.get("source_id"),
                    "world_revision": row.get("world_revision"),
                    "visibility": row.get("visibility"),
                }
            )
        return exported
    return []


async def _replace_memories_compat(api: Any, game_key: str, entries: list[dict[str, Any]]) -> int:
    if hasattr(api, "replace_game_memories"):
        return int(await api.replace_game_memories(game_key, entries))
    if not entries:
        return 0
    memory_store = getattr(api, "memory", None)
    if memory_store is None or not hasattr(memory_store, "apply_delta"):
        return 0
    inst = api.get_game_instance(game_key) if hasattr(api, "get_game_instance") else None
    namespace = str(getattr(inst, "memory_namespace", "") or "")
    if not namespace:
        if hasattr(api, "parse_game_key"):
            namespace = str(api.parse_game_key(game_key))
        else:
            namespace = str(tuple(game_key.split("|")))
    count = 0
    for item in entries:
        if not isinstance(item, dict):
            continue
        entity = str(item.get("entity") or "").strip()
        relation = str(item.get("relation") or "").strip()
        value = str(item.get("value") or "").strip()
        if not entity or not relation or not value:
            continue
        status = str(item.get("status") or "active")
        if status != "active":
            continue
        rnd = int(item.get("source_round") or 0)
        await memory_store.apply_delta(
            namespace,
            {
                "add": [
                    {
                        "entity": entity,
                        "relation": relation,
                        "value": value,
                        "confidence": float(item.get("confidence", 1.0)),
                        "memory_kind": item.get("memory_kind") or "soft",
                        "source_kind": item.get("source_kind"),
                        "source_id": item.get("source_id"),
                        "world_revision": item.get("world_revision"),
                        "visibility": item.get("visibility"),
                    }
                ]
            },
            round_number=rnd,
        )
        count += 1
    return count


def _get_service(request: web.Request) -> HandoffSyncService:
    from src.webui.routes._common import _get_api
    from src.webui.server_identity import server_instance_id

    existing = request.app.get(_SERVICE_KEY)
    if existing is not None:
        return existing
    holder = request.app.get(_HOLDER_KEY)
    if isinstance(holder, dict) and isinstance(holder.get("service"), HandoffSyncService):
        return holder["service"]

    api = _get_api(request)
    data_dir = Path(request.app[_DATA_DIR_KEY])
    service = HandoffSyncService(
        HandoffDependencies(
            data_dir=data_dir,
            server_instance_id=lambda: server_instance_id(request.app),
            list_games=api.list_games,
            get_game_instance=api.get_game_instance,
            save_game_instance=api.save_game_instance,
            export_game_package=api.export_game_package,
            import_game_package=api.import_game_package,
            delete_game=api.delete_game,
            export_game_memories=lambda gk: _export_memories_compat(api, gk),
            replace_game_memories=lambda gk, entries: _replace_memories_compat(api, gk, entries),
        )
    )
    if isinstance(holder, dict):
        holder["service"] = service
    return service


def _err(exc: HandoffError) -> web.Response:
    body: dict[str, Any] = {"ok": False, "error_code": exc.code, "error": str(exc)}
    if exc.details:
        body["details"] = exc.details
    return web.json_response(body, status=exc.status, headers={"Cache-Control": "no-store"})


async def _read_json(request: web.Request) -> dict[str, Any]:
    try:
        data = await request.json()
    except Exception as exc:
        raise HandoffError("REQUEST_INVALID", "Request body must be valid JSON", status=400) from exc
    if not isinstance(data, dict):
        raise HandoffError("REQUEST_INVALID", "Request body must be a JSON object", status=400)
    return data


async def _read_upload(request: web.Request) -> bytes:
    if request.content_type == "multipart/form-data":
        reader = await request.multipart()
        buf = bytearray()
        async for part in reader:
            if part.name not in ("file", "package", "handoff"):
                continue
            while True:
                chunk = await part.read_chunk()
                if not chunk:
                    break
                if len(buf) + len(chunk) > MAX_HANDOFF_BYTES:
                    raise HandoffError("HANDOFF_TOO_LARGE", "Uploaded handoff package exceeds limit", status=413)
                buf.extend(chunk)
            return bytes(buf)
        raise HandoffError("HANDOFF_FILE_MISSING", "Multipart field 'file' is required", status=400)
    raw = await request.read()
    if len(raw) > MAX_HANDOFF_BYTES:
        raise HandoffError("HANDOFF_TOO_LARGE", "Uploaded handoff package exceeds limit", status=413)
    if not raw:
        raise HandoffError("HANDOFF_FILE_MISSING", "Empty request body", status=400)
    return raw


def _confirm_denied(request: web.Request) -> web.Response | None:
    from src.webui.routes._common import _require_confirmed_request

    return _require_confirmed_request(request)


async def _catalog(request: web.Request) -> web.Response:
    if denied := _owner_denied(request):
        return denied
    try:
        return web.json_response(_get_service(request).build_local_catalog(), headers={"Cache-Control": "no-store"})
    except HandoffError as exc:
        return _err(exc)


async def _export(request: web.Request) -> web.Response:
    if denied := _owner_denied(request):
        return denied
    try:
        payload, manifest = _get_service(request).export_handoff_package(request.match_info["sync_id"])
    except HandoffError as exc:
        return _err(exc)
    return web.Response(
        body=payload,
        content_type="application/zip",
        headers={
            "Cache-Control": "no-store",
            "Content-Disposition": f'attachment; filename="{manifest["sync_id"]}.dfhandoff.zip"',
            "X-Handoff-Sync-Id": manifest["sync_id"],
            "X-Handoff-State-Sha256": manifest["state_sha256"],
        },
    )


async def _import(request: web.Request) -> web.Response:
    if denied := _owner_denied(request):
        return denied
    if denied := _confirm_denied(request):
        return denied
    try:
        payload = await _read_upload(request)
        res = await _get_service(request).import_handoff_package(
            payload,
            strategy=str(request.query.get("strategy") or "fast_forward").strip(),
            owner_uid=str(request.get("user_id") or ""),
        )
    except HandoffError as exc:
        return _err(exc)
    return web.json_response(res, headers={"Cache-Control": "no-store"})


async def _peers_list(request: web.Request) -> web.Response:
    if denied := _owner_denied(request):
        return denied
    return web.json_response({"ok": True, "peers": _get_service(request).list_peers()}, headers={"Cache-Control": "no-store"})


async def _peer_pair(request: web.Request) -> web.Response:
    if denied := _owner_denied(request):
        return denied
    if denied := _confirm_denied(request):
        return denied
    try:
        body = await _read_json(request)
        res = await _get_service(request).pair_with_peer(
            url=str(body.get("url") or ""),
            code=str(body.get("code") or ""),
            access_password=str(body.get("access_password") or ""),
            label=str(body.get("label") or ""),
        )
    except HandoffError as exc:
        return _err(exc)
    return web.json_response(res, headers={"Cache-Control": "no-store"})


async def _peer_delete(request: web.Request) -> web.Response:
    if denied := _owner_denied(request):
        return denied
    if denied := _confirm_denied(request):
        return denied
    removed = _get_service(request).delete_peer(request.match_info["peer_id"])
    if not removed:
        return web.json_response({"ok": False, "error_code": "HANDOFF_PEER_NOT_FOUND", "error": "Peer not found"}, status=404)
    return web.json_response({"ok": True}, headers={"Cache-Control": "no-store"})


async def _peer_compare(request: web.Request) -> web.Response:
    if denied := _owner_denied(request):
        return denied
    try:
        res = await _get_service(request).compare_with_peer(request.match_info["peer_id"])
    except HandoffError as exc:
        return _err(exc)
    return web.json_response(res, headers={"Cache-Control": "no-store"})


async def _peer_pull(request: web.Request) -> web.Response:
    if denied := _owner_denied(request):
        return denied
    if denied := _confirm_denied(request):
        return denied
    try:
        body = await _read_json(request)
        res = await _get_service(request).pull_from_peer(
            request.match_info["peer_id"],
            str(body.get("sync_id") or body.get("game_key") or ""),
            strategy=str(body.get("strategy") or "fast_forward"),
            owner_uid=str(request.get("user_id") or ""),
        )
    except HandoffError as exc:
        return _err(exc)
    return web.json_response(res, headers={"Cache-Control": "no-store"})


async def _peer_push(request: web.Request) -> web.Response:
    if denied := _owner_denied(request):
        return denied
    if denied := _confirm_denied(request):
        return denied
    try:
        body = await _read_json(request)
        res = await _get_service(request).push_to_peer(
            request.match_info["peer_id"],
            str(body.get("sync_id") or body.get("game_key") or ""),
            strategy=str(body.get("strategy") or "fast_forward"),
        )
    except HandoffError as exc:
        return _err(exc)
    return web.json_response(res, headers={"Cache-Control": "no-store"})


async def _webdav_get(request: web.Request) -> web.Response:
    if denied := _owner_denied(request):
        return denied
    return web.json_response({"ok": True, "webdav": _get_service(request).get_webdav_config()}, headers={"Cache-Control": "no-store"})


async def _webdav_save(request: web.Request) -> web.Response:
    if denied := _owner_denied(request):
        return denied
    if denied := _confirm_denied(request):
        return denied
    try:
        body = await _read_json(request)
        res = _get_service(request).save_webdav_config(body)
    except HandoffError as exc:
        return _err(exc)
    return web.json_response(res, headers={"Cache-Control": "no-store"})


async def _webdav_compare(request: web.Request) -> web.Response:
    if denied := _owner_denied(request):
        return denied
    try:
        res = await _get_service(request).compare_with_webdav()
    except HandoffError as exc:
        return _err(exc)
    return web.json_response(res, headers={"Cache-Control": "no-store"})


async def _webdav_push(request: web.Request) -> web.Response:
    if denied := _owner_denied(request):
        return denied
    if denied := _confirm_denied(request):
        return denied
    try:
        body = await _read_json(request)
        res = await _get_service(request).push_to_webdav(
            str(body.get("sync_id") or body.get("game_key") or ""),
            strategy=str(body.get("strategy") or "fast_forward"),
        )
    except HandoffError as exc:
        return _err(exc)
    return web.json_response(res, headers={"Cache-Control": "no-store"})


async def _webdav_pull(request: web.Request) -> web.Response:
    if denied := _owner_denied(request):
        return denied
    if denied := _confirm_denied(request):
        return denied
    try:
        body = await _read_json(request)
        res = await _get_service(request).pull_from_webdav(
            str(body.get("sync_id") or ""),
            strategy=str(body.get("strategy") or "fast_forward"),
            owner_uid=str(request.get("user_id") or ""),
        )
    except HandoffError as exc:
        return _err(exc)
    return web.json_response(res, headers={"Cache-Control": "no-store"})


def register_android_handoff_if_missing(app: web.Application, *, data_dir: Path) -> bool:
    """Register fallback /api/sync/handoff/* routes if core did not provide them."""
    if _has_native_handoff_routes(app):
        logger.info("Core already provides /api/sync/handoff/*; skipping Android compat mount")
        return False

    app[_DATA_DIR_KEY] = Path(data_dir)
    app[_HOLDER_KEY] = {}
    app.router.add_get("/api/sync/handoff/catalog", _catalog)
    app.router.add_get("/api/sync/handoff/packages/{sync_id}", _export)
    app.router.add_post("/api/sync/handoff/packages/import", _import)
    app.router.add_get("/api/sync/handoff/peers", _peers_list)
    app.router.add_post("/api/sync/handoff/peers/pair", _peer_pair)
    app.router.add_delete("/api/sync/handoff/peers/{peer_id}", _peer_delete)
    app.router.add_get("/api/sync/handoff/peers/{peer_id}/compare", _peer_compare)
    app.router.add_post("/api/sync/handoff/peers/{peer_id}/pull", _peer_pull)
    app.router.add_post("/api/sync/handoff/peers/{peer_id}/push", _peer_push)
    app.router.add_get("/api/sync/handoff/webdav/config", _webdav_get)
    app.router.add_post("/api/sync/handoff/webdav/config", _webdav_save)
    app.router.add_get("/api/sync/handoff/webdav/compare", _webdav_compare)
    app.router.add_post("/api/sync/handoff/webdav/push", _webdav_push)
    app.router.add_post("/api/sync/handoff/webdav/pull", _webdav_pull)
    logger.info("Mounted Android cross-device handoff routes (/api/sync/handoff/*)")
    return True
