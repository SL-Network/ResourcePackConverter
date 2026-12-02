#!/usr/bin/env python3
"""Bake 1.21.4+ deleted models/item/<id>.json shims into the converter jar.

Reads knowledge/vanilla/<version>/assets/minecraft/items and models/item.
Writes conversions/Forwards/src/main/resources/forwards/deleted_item_models.json
and vanilla_item_stems.json (item ids that version still defines).
Versions whose maps match the previous kept version are omitted; runtime picks
the newest kept version at or before the conversion target.
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REPO = ROOT.parent
VANILLA = ROOT / "knowledge" / "vanilla"
PROTOCOL = REPO / "library" / "src" / "main" / "resources" / "protocol.json"
DEST = (
    REPO
    / "conversions"
    / "Forwards"
    / "src"
    / "main"
    / "resources"
    / "forwards"
    / "deleted_item_models.json"
)
STEMS_DEST = DEST.with_name("vanilla_item_stems.json")


def display_model(item_def: dict) -> str | None:
    node = item_def.get("model")
    if not isinstance(node, dict):
        return None
    typ = node.get("type")
    if typ in ("minecraft:model", "model"):
        mid = node.get("model")
        return mid if isinstance(mid, str) and mid else None
    if typ in ("minecraft:select", "minecraft:range_dispatch", "select", "range_dispatch"):
        fallback = node.get("fallback")
        if isinstance(fallback, dict) and fallback.get("type") in ("minecraft:model", "model"):
            mid = fallback.get("model")
            return mid if isinstance(mid, str) and mid else None
    return None


def main() -> int:
    if not VANILLA.is_dir() or not PROTOCOL.is_file():
        print(
            f"[embed_deleted_item_models] skip; missing {VANILLA} or {PROTOCOL}",
            file=sys.stderr,
        )
        return 0
    proto = json.loads(PROTOCOL.read_text(encoding="utf-8"))
    versions: list[str] = []
    maps: list[dict[str, str]] = []
    stem_lists: list[list[str]] = []
    for ver, info in proto.items():
        if not isinstance(info, dict) or info.get("protocol_version", 0) < 769:
            continue
        items = VANILLA / ver / "assets" / "minecraft" / "items"
        models = VANILLA / ver / "assets" / "minecraft" / "models" / "item"
        if not items.is_dir():
            continue
        mapping: dict[str, str] = {}
        for item_file in sorted(items.glob("*.json")):
            stem = item_file.stem
            if (models / f"{stem}.json").is_file():
                continue
            try:
                data = json.loads(item_file.read_text(encoding="utf-8"))
            except (OSError, json.JSONDecodeError):
                continue
            mid = display_model(data)
            if not mid or mid == f"minecraft:item/{stem}":
                continue
            mapping[stem] = mid
        versions.append(ver)
        maps.append(mapping)
        stem_lists.append(sorted(p.stem for p in items.glob("*.json")))

    kept: dict[str, dict[str, str]] = {}
    prev: dict[str, str] | None = None
    for ver, mapping in zip(versions, maps):
        if prev is not None and mapping == prev:
            continue
        kept[ver] = mapping
        prev = mapping

    kept_stems: dict[str, list[str]] = {}
    prev_stems: list[str] | None = None
    for ver, stems in zip(versions, stem_lists):
        if prev_stems is not None and stems == prev_stems:
            continue
        kept_stems[ver] = stems
        prev_stems = stems

    if not kept:
        print("[embed_deleted_item_models] no vanilla item defs found", file=sys.stderr)
        return 0

    DEST.parent.mkdir(parents=True, exist_ok=True)
    DEST.write_text(json.dumps(kept, separators=(",", ":"), sort_keys=True), encoding="utf-8")
    STEMS_DEST.write_text(
        json.dumps(kept_stems, separators=(",", ":"), sort_keys=True),
        encoding="utf-8",
    )
    print(
        f"[embed_deleted_item_models] {DEST.name} versions={list(kept)} bytes={DEST.stat().st_size}"
    )
    print(
        f"[embed_deleted_item_models] {STEMS_DEST.name} versions={list(kept_stems)} "
        f"bytes={STEMS_DEST.stat().st_size}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
