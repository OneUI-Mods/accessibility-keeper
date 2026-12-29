#!/usr/bin/env python3
"""ライセンス一覧をリリース版の解決済み依存関係と照合する。"""
import hashlib
import json
from pathlib import Path

# 見出しが残っていても本文の欠落を検出できるよう、AppBatteryTools の原文の SHA-256 を固定する。
FULL_TEXT_SHA256 = {
    "org.luckypray:dexkit": "41d5f455fd3514b0f0ff15412a8b3252821d59981cc797a23ff817958b16bde3",
    "dev.rikka.ndk.thirdparty:cxx": "539dd7aed86e8a4f12cbdd0e6c50c189c7d74847e4fecc64ce2c6ee3a01da38b",
}

root = Path(__file__).resolve().parent.parent
runtime = set((root / "app/build/runtime-dependencies.txt").read_text().splitlines())
assets = root / "app/src/main/assets"
items = json.loads((assets / "legal/libraries.json").read_text())
listed = {
    item["id"] + ":" + item["version"]
    for item in items
    if ":" in item["id"] and not item.get("reference", False)
}
if listed != runtime:
    raise SystemExit(
        "License catalog must match release dependencies. Update legal/libraries.json."
    )
for item in items:
    asset = assets / item["asset"]
    if not asset.is_file():
        raise SystemExit("Missing license file: " + item["asset"])
    component = item["id"]
    if component in FULL_TEXT_SHA256:
        content = asset.read_bytes()
        if component == "org.luckypray:dexkit":
            for title in ("GNU LESSER GENERAL PUBLIC LICENSE", "GNU GENERAL PUBLIC LICENSE"):
                if title.encode() not in content:
                    raise SystemExit(f"Missing {title} in {item['asset']} for DexKit")
        if hashlib.sha256(content).hexdigest() != FULL_TEXT_SHA256[component]:
            raise SystemExit(f"Incomplete or modified license: {component} ({item['asset']})")
    notice = item.get("notice", "")
    if notice.startswith("legal/") and not (assets / notice).is_file():
        raise SystemExit("Missing attribution file: " + notice)
print(f"License catalog verified: {len(runtime)} runtime components.")
