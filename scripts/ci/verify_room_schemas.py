#!/usr/bin/env python3
"""Проверяет экспорт Room для всех вариантов приложения без сборки."""

import json
import argparse
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
DATABASE = "ru.bruce.dispatcherinbox.data.InboxDatabase"
VARIANTS = ("debug", "release")
VERSIONS = (3, 4, 5, 6)


def load_schema(variant: str, version: int) -> dict:
    path = ROOT / "app" / "schemas" / variant / DATABASE / f"{version}.json"
    raw = path.read_text(encoding="utf-8")
    if not raw.strip():
        raise ValueError(f"пустая Room-схема: {path.relative_to(ROOT)}")
    value = json.loads(raw)
    database = value.get("database")
    if not isinstance(database, dict) or database.get("version") != version:
        raise ValueError(f"неверная версия Room-схемы: {path.relative_to(ROOT)}")
    if not isinstance(database.get("identityHash"), str) or not database["identityHash"]:
        raise ValueError(f"нет identityHash: {path.relative_to(ROOT)}")
    if not isinstance(database.get("entities"), list) or not database["entities"]:
        raise ValueError(f"нет entities: {path.relative_to(ROOT)}")
    return value


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--historical-only", action="store_true",
                        help="проверить исторические схемы v3–v5 без текущей v6")
    args = parser.parse_args()
    versions = VERSIONS[:-1] if args.historical_only else VERSIONS
    schemas = {(variant, version): load_schema(variant, version)
               for variant in VARIANTS for version in versions}
    for version in versions:
        debug_hash = schemas[("debug", version)]["database"]["identityHash"]
        release_hash = schemas[("release", version)]["database"]["identityHash"]
        if debug_hash != release_hash:
            raise ValueError(f"Room-схемы debug/release различаются для версии {version}")
    version_text = ", ".join(map(str, versions))
    print(f"Room-схемы debug/release: версии {version_text} читаемы; identityHash совпадают.")


if __name__ == "__main__":
    main()
