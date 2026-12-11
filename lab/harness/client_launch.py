#!/usr/bin/env python3
"""Install an offline Minecraft client, load one resource pack, score latest.log.

Use harness/run_client.sh. That script creates the venv, selects xvfb when
there is no DISPLAY, and refuses 26.* without a real display.
"""
from __future__ import annotations

import argparse
import json
import os
import shutil
import signal
import subprocess
import sys
import time
import zipfile
from pathlib import Path

import score_client_log

ROOT = Path(__file__).resolve().parent.parent
MC_DIR = ROOT / ".cache" / "minecraft"
# CLIENT_RUNS_DIR isolates a batch from another process that clears the default folder.
RUNS_DIR = Path(os.environ.get("CLIENT_RUNS_DIR", str(ROOT / ".cache" / "client-runs")))
CLIENT_TIMEOUT_S = 180
SENTINEL_GRACE_S = 2
KILL_WAIT_S = 15
TEXTURE_FINDING_IDS = {
    "client_missing_texture",
    "client_model_load",
    "client_model_bake",
}


def _launcher():
    try:
        import minecraft_launcher_lib
    except ImportError:
        print(
            "[client] minecraft-launcher-lib is missing. Run ./harness/run_client.sh "
            "so it can install harness/requirements-client.txt into .cache/client-venv.",
            file=sys.stderr,
        )
        raise SystemExit(2)
    return minecraft_launcher_lib


def _callback():
    last = {"status": None}

    def set_status(status: str) -> None:
        if status != last["status"]:
            print(f"[client] {status}", file=sys.stderr, flush=True)
            last["status"] = status

    return {"setStatus": set_status, "setProgress": lambda _n: None, "setMax": lambda _n: None}


def _java_component(mc_dir: Path, version: str) -> str | None:
    path = mc_dir / "versions" / version / f"{version}.json"
    if not path.is_file():
        return None
    data = json.loads(path.read_text(encoding="utf-8"))
    java = data.get("javaVersion") or {}
    if java.get("component"):
        return java["component"]
    parent = data.get("inheritsFrom")
    if parent:
        return _java_component(mc_dir, parent)
    return None


def ensure_installed(version: str) -> None:
    lib = _launcher()
    MC_DIR.mkdir(parents=True, exist_ok=True)
    cb = _callback()
    print(f"[client] installing {version} into {MC_DIR}", file=sys.stderr, flush=True)
    lib.install.install_minecraft_version(version, str(MC_DIR), callback=cb)
    component = _java_component(MC_DIR, version)
    if component:
        print(f"[client] installing java runtime {component}", file=sys.stderr, flush=True)
        lib.runtime.install_jvm_runtime(component, str(MC_DIR), callback=cb)
    else:
        print("[client] version json has no java runtime; using java on PATH", file=sys.stderr)


def _zip_dir(src: Path, dest: Path) -> None:
    with zipfile.ZipFile(dest, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for path in sorted(src.rglob("*")):
            if path.is_file():
                zf.write(path, path.relative_to(src).as_posix())


def prepare_game_dir(version: str, pack: Path, name: str) -> Path:
    pack = pack.resolve()
    if pack.is_dir():
        if not (pack / "pack.mcmeta").is_file():
            raise SystemExit(f"[client] no pack.mcmeta in {pack}")
    elif not (pack.is_file() and pack.suffix == ".zip"):
        raise SystemExit(f"[client] pack must be a directory or a .zip: {pack}")

    game = RUNS_DIR / f"{version}_{name}_{time.time_ns()}"
    rp = game / "resourcepacks"
    rp.mkdir(parents=True)
    zip_path = rp / f"{name}.zip"
    if pack.is_file():
        shutil.copyfile(pack, zip_path)
    else:
        _zip_dir(pack, zip_path)
    # Before 1.13 options.txt lists the bare zip name; 1.13+ uses "file/" and "vanilla".
    parts = version.split(".")
    legacy_options = len(parts) > 1 and parts[0] == "1" and parts[1].isdigit() and int(parts[1]) < 13
    entries = [f"{name}.zip"] if legacy_options else ["vanilla", f"file/{name}.zip"]
    listed = json.dumps(entries, separators=(",", ":"))
    (game / "options.txt").write_text(
        f"resourcePacks:{listed}\nincompatibleResourcePacks:[]\n",
        encoding="utf-8",
    )
    return game


def _command(version: str, game_dir: Path) -> list[str]:
    lib = _launcher()
    options = {
        "username": "ci",
        "uuid": "00000000-0000-0000-0000-000000000000",
        "token": "0",
        "gameDirectory": str(game_dir),
        "customResolution": True,
        "resolutionWidth": "854",
        "resolutionHeight": "480",
        "enableLoggingConfig": True,
        "launcherName": "converter-client-smoke",
        "launcherVersion": "1",
    }
    return lib.command.get_minecraft_command(version, str(MC_DIR), options)


def _stop(proc: subprocess.Popen) -> None:
    if proc.poll() is not None:
        return
    try:
        os.killpg(proc.pid, signal.SIGTERM)
    except ProcessLookupError:
        return
    try:
        proc.wait(timeout=KILL_WAIT_S)
    except subprocess.TimeoutExpired:
        try:
            os.killpg(proc.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
        proc.wait(timeout=10)


def launch_and_score(version: str, pack: Path, name: str | None = None) -> dict:
    pack_name = name or (pack.stem if pack.suffix == ".zip" else pack.name)
    game_dir = prepare_game_dir(version, pack, pack_name)
    command = _command(version, game_dir)
    log_path = game_dir / "logs" / "latest.log"
    stdout_path = game_dir / "stdout.log"
    print(f"[client] launching {version} pack={pack_name} gameDir={game_dir}", file=sys.stderr, flush=True)
    env = os.environ.copy()
    env.setdefault("ALSOFT_DRIVERS", "null")
    with stdout_path.open("w", encoding="utf-8") as stdout:
        proc = subprocess.Popen(
            command,
            cwd=str(game_dir),
            env=env,
            stdout=stdout,
            stderr=subprocess.STDOUT,
            start_new_session=True,
        )
        deadline = time.monotonic() + CLIENT_TIMEOUT_S
        try:
            while time.monotonic() < deadline:
                if log_path.is_file():
                    text = log_path.read_text(encoding="utf-8", errors="replace")
                    if score_client_log._SENTINEL in text:
                        time.sleep(SENTINEL_GRACE_S)
                        break
                if proc.poll() is not None:
                    break
                time.sleep(0.5)
        finally:
            _stop(proc)
    time.sleep(0.5)
    return score_client_log.write_report(
        log_path=log_path,
        version=version,
        name=pack_name,
        pack=str(pack),
    )


def _require_display_for_vulkan(version: str) -> None:
    if os.environ.get("DISPLAY"):
        return
    if version.startswith("26."):
        print(
            "[client] 26.x needs a real DISPLAY (Vulkan). Refusing to start without one.",
            file=sys.stderr,
        )
        raise SystemExit(2)


def self_test(version: str) -> int:
    _require_display_for_vulkan(version)
    ensure_installed(version)
    valid_pack = ROOT / "fixtures" / "client" / "valid"
    missing_pack = ROOT / "fixtures" / "client" / "missing_texture"
    valid = launch_and_score(version, valid_pack)
    missing = launch_and_score(version, missing_pack)
    texture_hits = [f for f in missing["findings"] if f.get("id") in TEXTURE_FINDING_IDS]
    if valid["ok"] and not missing["ok"] and texture_hits:
        print("[client] self-test OK", file=sys.stderr)
        return 0
    print("[client] self-test FAILED", file=sys.stderr)
    if not valid["ok"]:
        print("[client] valid pack was not ok", file=sys.stderr)
    if missing["ok"] or not texture_hits:
        print("[client] missing_texture pack did not produce a texture/model finding", file=sys.stderr)
    return 1


def main() -> int:
    ap = argparse.ArgumentParser(description="Launch a Minecraft client against one resource pack")
    ap.add_argument("--version", required=True)
    ap.add_argument("--pack", type=Path)
    ap.add_argument("--name")
    ap.add_argument("--self-test", action="store_true")
    args = ap.parse_args()
    _require_display_for_vulkan(args.version)
    if args.self_test:
        return self_test(args.version)
    if args.pack is None:
        ap.error("--pack is required unless --self-test is set")
    ensure_installed(args.version)
    report = launch_and_score(args.version, args.pack, args.name)
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
