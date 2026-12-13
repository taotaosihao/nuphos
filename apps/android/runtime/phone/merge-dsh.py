"""Merge two local build outputs without changing the base Codex adapter."""
import json
import sys
from pathlib import Path, PurePosixPath
from zipfile import ZipFile, ZIP_DEFLATED

base, engine, stage, out = map(Path, sys.argv[1:])
with ZipFile(base) as src, ZipFile(engine) as dsh:
    manifest = json.loads(src.read("rt/manifest.json"))
    version = json.loads(dsh.read("node_modules/@deepseek-ai/dsh/package.json"))["version"]
    assert version == "0.2.2-rc.5" and set(manifest["adapters"]) == {"codex"}
    manifest["adapters"]["dsh"] = {"entry": "index.mjs", "version": "dsh@" + version}
    with ZipFile(out, "w", ZIP_DEFLATED, compresslevel=2) as dst:
        for name in src.namelist():
            if name not in ("rt/manifest.json", "phone.cjs"):
                dst.writestr(name, src.read(name))
        dst.writestr("rt/manifest.json", json.dumps(manifest))
        for file in sorted(stage.rglob("*")):
            if file.is_file():
                dst.write(file, file.relative_to(stage))
        for name in dsh.namelist():
            path = PurePosixPath(name)
            if path.is_absolute() or ".." in path.parts:
                raise ValueError(name)
            if not name.endswith("/"):
                dst.writestr("dsh/" + name, dsh.read(name))
