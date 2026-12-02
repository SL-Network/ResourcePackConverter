#!/usr/bin/env python3
"""Score a Minecraft client latest.log for resource-pack load failures.

Emits reports/client_<version>_<name>.json and exits 1 when the log shows
missing textures, model bake errors, duplicate sprites, an incompatible pack,
or model/texture JSON parse failures. A startup that never reaches
"Sound engine started" is also a failure.
"""
from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

# Substrings and phrases the client actually prints. 1.21.x often says
# "Missing textures in model" / "Unable to load texture" rather than the
# older "Using missing texture, unable to load".
_LINE_PATTERNS: list[tuple[str, re.Pattern[str]]] = [
    (
        "client_missing_texture",
        re.compile(
            r"Using missing texture, unable to load|Unable to load texture|Missing textures in model",
            re.IGNORECASE,
        ),
    ),
    ("client_model_load", re.compile(r"Unable to load model", re.IGNORECASE)),
    ("client_model_bake", re.compile(r"Unable to bake", re.IGNORECASE)),
    ("client_duplicate_sprite", re.compile(r"Duplicate sprite", re.IGNORECASE)),
    (
        "client_incompatible_pack",
        re.compile(r"incompatible", re.IGNORECASE),
    ),
    (
        "client_json_parse",
        re.compile(
            r"Couldn't parse|JsonSyntaxException|JsonParseException|Failed to load model|"
            r"Failed to parse .*(model|json|texture|blockstate)",
            re.IGNORECASE,
        ),
    ),
    (
        "client_shader_compile",
        re.compile(
            r"Couldn't compile|Couldn't find source for|Failed to load required shader|"
            r"undefined variable|conflicts with previous declaration|"
            r"already declared in the default uniform block",
            re.IGNORECASE,
        ),
    ),
    (
        "client_pack_rejected",
        re.compile(
            r"removing all selected resourcepacks|Caught error loading resourcepacks",
            re.IGNORECASE,
        ),
    ),
]

# A matching log line often continues on indented lines (the missing texture id).
_LOG_LINE = re.compile(r"^\[")

_SENTINEL = "Sound engine started"
_MAX_FINDINGS = 200


def score_log(text: str) -> list[dict]:
    """Return error findings for one client log."""
    findings: list[dict] = []
    seen: set[tuple[str, str]] = set()
    lines = text.splitlines()
    index = 0
    while index < len(lines):
        line = lines[index].strip()
        index += 1
        if not line:
            continue
        matched = False
        for fid, pattern in _LINE_PATTERNS:
            if fid == "client_incompatible_pack" and not re.search(r"pack", line, re.IGNORECASE):
                continue
            if not pattern.search(line):
                continue
            extra: list[str] = []
            while index < len(lines):
                nxt = lines[index]
                if not nxt.strip():
                    index += 1
                    continue
                if _LOG_LINE.match(nxt.strip()):
                    break
                extra.append(nxt.strip())
                index += 1
            msg = line if not extra else line + " | " + " | ".join(extra)
            key = (fid, msg)
            if key not in seen:
                seen.add(key)
                findings.append({"level": "error", "id": fid, "msg": msg[:2000]})
            matched = True
            break
        if matched and len(findings) >= _MAX_FINDINGS:
            findings.append(
                {
                    "level": "error",
                    "id": "client_log_truncated",
                    "msg": f"stopped after {_MAX_FINDINGS} matching lines",
                }
            )
            break
    if _SENTINEL not in text:
        tail = [ln.strip() for ln in text.splitlines() if ln.strip()][-3:]
        msg = f"startup did not reach {_SENTINEL!r}"
        if tail:
            msg += "; last lines: " + " | ".join(tail)
        findings.append({"level": "error", "id": "client_not_ready", "msg": msg[:2000]})
    return findings


def write_report(
    *,
    log_path: Path,
    version: str,
    name: str,
    pack: str,
    text: str | None = None,
) -> dict:
    if text is None:
        if log_path.is_file():
            text = log_path.read_text(encoding="utf-8", errors="replace")
        else:
            text = ""
    findings = score_log(text)
    if not log_path.is_file():
        findings.insert(
            0,
            {
                "level": "error",
                "id": "client_log_missing",
                "msg": f"no client log at {log_path}",
            },
        )
    errors = [f for f in findings if f.get("level") == "error"]
    report = {
        "pack": pack,
        "name": name,
        "to": version,
        "log": str(log_path),
        "ok": len(errors) == 0,
        "error_count": len(errors),
        "findings": findings,
    }
    out_dir = Path(__file__).resolve().parent.parent / "reports"
    out_dir.mkdir(parents=True, exist_ok=True)
    out_path = out_dir / f"client_{version}_{name}.json"
    out_path.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(json.dumps(report, indent=2))
    print(f"[client] wrote {out_path}", file=sys.stderr)
    return report


def main() -> int:
    ap = argparse.ArgumentParser(description="Score a Minecraft client log for pack load errors")
    ap.add_argument("--log", type=Path, required=True)
    ap.add_argument("--version", required=True)
    ap.add_argument("--name", required=True)
    ap.add_argument("--pack", default="")
    args = ap.parse_args()
    report = write_report(
        log_path=args.log,
        version=args.version,
        name=args.name,
        pack=args.pack,
    )
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
