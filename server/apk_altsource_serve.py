#!/usr/bin/env python3
"""AltSource JSON generator + HTTP server for a directory of APKs.

ipa-altsource の Android 版。`apk_dir` 内の *.apk を走査し、package / version /
アプリ名 / minSdk / アイコンを抽出して AltSource 互換 JSON を `/altsource.json`
(と `/`) で返す。その他のパスは静的配信 (APK ダウンロード)。
`/icons/<package>.png` は APK から抽出したアイコンを返す。

メタデータ抽出: `aapt2 dump badging` があればそれを使い (ラベル/アイコン解決が
正確)、無ければ標準ライブラリだけで AndroidManifest.xml (バイナリXML) を直接
パースする (package/version/minSdk のみ、名前はファイル名)。
同じ package が複数あれば最新 versionCode のみを載せる。

stdlib only。
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import socketserver
import struct
import subprocess
import sys
import tempfile
import threading
import zipfile
from datetime import datetime, timezone
from http.server import SimpleHTTPRequestHandler
from pathlib import Path

try:
    import apk_icon
except Exception:  # Pillow/cairosvg 未導入でもサーバは動く
    apk_icon = None

# --------------------------------------------------------------------------
# binary AndroidManifest.xml (AXML) minimal parser — aapt2 fallback
# --------------------------------------------------------------------------

def _parse_axml(data: bytes) -> dict:
    """Return {'package','versionCode','versionName','minSdk'} from binary manifest."""
    if struct.unpack_from("<H", data, 0)[0] != 0x0003:
        raise ValueError("not AXML")
    pos = struct.unpack_from("<H", data, 2)[0]  # header size
    strings: list[str] = []
    out: dict = {}
    total = len(data)
    while pos + 8 <= total:
        ctype, hsize, csize = struct.unpack_from("<HHI", data, pos)
        if csize == 0:
            break
        if ctype == 0x0001:  # string pool
            count, _styles, flags, str_start, _ = struct.unpack_from("<IIIII", data, pos + 8)
            utf8 = bool(flags & 0x100)
            offs = struct.unpack_from(f"<{count}I", data, pos + 28)
            base = pos + str_start
            for o in offs:
                p = base + o
                if utf8:
                    n = data[p]; p += 2 if n & 0x80 else 1
                    if n & 0x80:
                        n = ((n & 0x7F) << 8) | data[p - 1]
                    b = data[p]; p += 1
                    if b & 0x80:
                        b = ((b & 0x7F) << 8) | data[p]; p += 1
                    strings.append(data[p:p + b].decode("utf-8", "replace"))
                else:
                    n = struct.unpack_from("<H", data, p)[0]; p += 2
                    if n & 0x8000:
                        n = ((n & 0x7FFF) << 16) | struct.unpack_from("<H", data, p)[0]; p += 2
                    strings.append(data[p:p + n * 2].decode("utf-16le", "replace"))
        elif ctype == 0x0102:  # start element
            name_i = struct.unpack_from("<I", data, pos + 20)[0]
            attr_start, attr_size, attr_count = struct.unpack_from("<HHH", data, pos + 24)
            ename = strings[name_i] if name_i < len(strings) else ""
            if ename in ("manifest", "uses-sdk"):
                ap = pos + 16 + attr_start
                for i in range(attr_count):
                    _ns, n_i, raw_i, _sz, _r0, dtype, dval = struct.unpack_from(
                        "<IIIHBBI", data, ap + i * attr_size)
                    an = strings[n_i] if n_i < len(strings) else ""
                    if raw_i != 0xFFFFFFFF and raw_i < len(strings):
                        val = strings[raw_i]
                    elif dtype == 0x10:  # int dec
                        val = str(dval)
                    else:
                        val = str(dval)
                    if ename == "manifest":
                        if an == "package": out["package"] = val
                        elif an == "versionCode": out["versionCode"] = int(dval)
                        elif an == "versionName": out["versionName"] = val
                        elif an == "split": out["split"] = val
                    elif an == "minSdkVersion":
                        out["minSdk"] = val
        pos += csize
    return out


def _meta_from_axml(apk: Path) -> dict | None:
    try:
        with zipfile.ZipFile(apk) as z:
            m = _parse_axml(z.read("AndroidManifest.xml"))
    except Exception:
        return None
    if not m.get("package"):
        return None
    return {
        "package": m["package"],
        "version": str(m.get("versionName") or m.get("versionCode") or "0"),
        "version_code": int(m.get("versionCode") or 0),
        "name": apk.stem,
        "min_sdk": str(m.get("minSdk") or ""),
        "icon_path": None,
    }


# --------------------------------------------------------------------------
# aapt2 badging
# --------------------------------------------------------------------------

def _find_aapt2() -> str | None:
    p = shutil.which("aapt2")
    if p:
        return p
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if sdk:
        cands = sorted(Path(sdk).glob("build-tools/*/aapt2"), reverse=True)
        if cands:
            return str(cands[0])
    return None


_AAPT2 = _find_aapt2()


def _meta_from_aapt2(apk: Path) -> dict | None:
    if not _AAPT2:
        return None
    try:
        r = subprocess.run([_AAPT2, "dump", "badging", str(apk)],
                           capture_output=True, text=True, timeout=60)
    except Exception:
        return None
    if r.returncode != 0:
        return None
    txt = r.stdout
    m = re.search(r"^package: name='([^']*)' versionCode='(\d*)' versionName='([^']*)'", txt, re.M)
    if not m:
        return None
    pkg, vcode, vname = m.group(1), m.group(2), m.group(3)
    sdk = re.search(r"^sdkVersion:'(\d+)'", txt, re.M)
    label = None
    for pat in (r"^application-label-ja:'([^']*)'", r"^application-label:'([^']*)'",
                r"^application: label='([^']*)'"):
        lm = re.search(pat, txt, re.M)
        if lm and lm.group(1):
            label = lm.group(1)
            break
    icons = [(int(d), p) for d, p in re.findall(r"^application-icon-(\d+):'([^']*)'", txt, re.M)]
    rasters = [(d, p) for d, p in icons if p.lower().endswith((".png", ".webp", ".jpg"))]
    if rasters:
        icon_path = max(rasters)[1]
    elif icons:
        icon_path = max(icons)[1]          # 適応型/ベクター等の XML (apk_icon で合成)
    else:
        im = re.search(r"^application: label='[^']*' icon='([^']*)'", txt, re.M)
        icon_path = im.group(1) if im and im.group(1) else None
    return {
        "package": pkg,
        "version": vname or vcode or "0",
        "version_code": int(vcode or 0),
        "name": label or apk.stem,
        "min_sdk": sdk.group(1) if sdk else "",
        "icon_path": icon_path,
    }


# --------------------------------------------------------------------------
# split APK バンドル (.xapk / .apks / .apkm)
# --------------------------------------------------------------------------

BUNDLE_EXTS = (".apks", ".xapk", ".apkm")


def _bundle_hint_package(z: zipfile.ZipFile) -> str | None:
    """xapk の manifest.json / apkm の info.json にあるパッケージ名 (ベース特定のヒント)"""
    for name, key in (("manifest.json", "package_name"), ("info.json", "pname")):
        try:
            return json.loads(z.read(name)).get(key) or None
        except Exception:
            continue
    return None


def _base_candidates(z: zipfile.ZipFile) -> list[str]:
    """ベース APK の候補をもっともらしい順に並べる (最終判定は AXML の split 属性)"""
    pkg = _bundle_hint_package(z)
    infos = [i for i in z.infolist() if i.filename.lower().endswith(".apk") and not i.is_dir()]

    def score(i: zipfile.ZipInfo) -> tuple:
        b = Path(i.filename).name.lower()
        if b in ("base.apk", "base-master.apk", "universal.apk") or (pkg and b == f"{pkg.lower()}.apk"):
            return (0, -i.file_size)
        if b.startswith(("config.", "split_", "split-", "base-")) or "/standalones/" in "/" + i.filename:
            return (2, -i.file_size)
        return (1, -i.file_size)

    return [i.filename for i in sorted(infos, key=score)]


def _extract_entry(bundle: Path, entry: str, dest_dir: Path) -> Path:
    out = dest_dir / "base.apk"
    with zipfile.ZipFile(bundle) as z, z.open(entry) as src, open(out, "wb") as dst:
        shutil.copyfileobj(src, dst, 1 << 20)
    return out


def find_base_entry(bundle: Path) -> str | None:
    """分割ではない (manifest に split 属性が無い) APK のエントリ名"""
    with zipfile.ZipFile(bundle) as z:
        for cand in _base_candidates(z):
            try:
                with z.open(cand) as f:
                    # 先頭の中央ディレクトリが末尾にあるので、一旦ディスクに出して読む
                    with tempfile.TemporaryFile() as tf:
                        shutil.copyfileobj(f, tf, 1 << 20)
                        tf.seek(0)
                        with zipfile.ZipFile(tf) as inner:
                            if "split" not in _parse_axml(inner.read("AndroidManifest.xml")):
                                return cand
            except Exception:
                continue
    return None


def read_bundle_metadata(bundle: Path) -> dict | None:
    entry = find_base_entry(bundle)
    if entry is None:
        return None
    with tempfile.TemporaryDirectory(prefix="apkbundle-") as td:
        base = _extract_entry(bundle, entry, Path(td))
        meta = _meta_from_aapt2(base)
        if meta is None:
            meta = _meta_from_axml(base)
            if meta is None:
                return None
            meta["name"] = bundle.stem
        elif meta["name"] == base.stem:       # ラベルが取れなかった
            meta["name"] = bundle.stem
    meta["bundle"] = bundle.suffix.lower()
    meta["base_entry"] = entry
    meta["sha256"] = _sha256(bundle)
    return meta


# --------------------------------------------------------------------------
# scan with persistent metadata cache (keyed by path + mtime + size)
# --------------------------------------------------------------------------

_cache_lock = threading.Lock()
_meta_cache: dict[str, dict] = {}
_cache_loaded = False


def _cache_file(cfg: dict) -> Path:
    return Path(cfg.get("cache_dir") or (Path(cfg["apk_dir"]) / ".cache")) / "meta.v2.json"


def _load_cache(cfg: dict) -> None:
    global _cache_loaded
    if _cache_loaded:
        return
    _cache_loaded = True
    try:
        _meta_cache.update(json.loads(_cache_file(cfg).read_text("utf-8")))
    except Exception:
        pass


def _save_cache(cfg: dict) -> None:
    f = _cache_file(cfg)
    try:
        f.parent.mkdir(parents=True, exist_ok=True)
        tmp = f.with_suffix(".tmp")
        tmp.write_text(json.dumps(_meta_cache, ensure_ascii=False), "utf-8")
        tmp.replace(f)
    except OSError:
        pass


def _sha256(p: Path) -> str:
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def read_apk_metadata(apk: Path) -> dict | None:
    if apk.suffix.lower() in BUNDLE_EXTS:
        return read_bundle_metadata(apk)
    meta = _meta_from_aapt2(apk) or _meta_from_axml(apk)
    if meta is None:
        return None
    meta["sha256"] = _sha256(apk)
    return meta


def scan_apks(cfg: dict) -> list[dict]:
    apk_dir = Path(cfg["apk_dir"])
    results: list[dict] = []
    dirty = False
    with _cache_lock:
        _load_cache(cfg)
        alive = set()
        for p in sorted(q for q in apk_dir.iterdir() if q.suffix.lower() in (".apk", *BUNDLE_EXTS)):
            if p.name.startswith(".") or not p.is_file():
                continue
            try:
                st = p.stat()
            except OSError:
                continue
            key = p.name
            alive.add(key)
            ent = _meta_cache.get(key)
            if not ent or ent.get("mtime") != st.st_mtime or ent.get("size") != st.st_size:
                meta = read_apk_metadata(p)
                ent = {"mtime": st.st_mtime, "size": st.st_size, "meta": meta}
                _meta_cache[key] = ent
                dirty = True
            if ent["meta"] is None:
                continue
            results.append({"file": p.name, "size": st.st_size, "mtime": st.st_mtime, **ent["meta"]})
        for k in list(_meta_cache):
            if k not in alive:
                del _meta_cache[k]
                dirty = True
        if dirty:
            _save_cache(cfg)
    return results


def dedupe_latest(apps: list[dict]) -> list[dict]:
    by_pkg: dict[str, dict] = {}
    for a in apps:
        prev = by_pkg.get(a["package"])
        if prev is None or (a["version_code"], a["mtime"]) > (prev["version_code"], prev["mtime"]):
            by_pkg[a["package"]] = a
    return sorted(by_pkg.values(), key=lambda a: a["name"].lower())


# --------------------------------------------------------------------------
# AltSource JSON
# --------------------------------------------------------------------------

def build_altsource(cfg: dict, apps: list[dict]) -> dict:
    from urllib.parse import quote
    base = cfg["base_url"].rstrip("/")
    json_path = cfg.get("json_path", "altsource.json").lstrip("/")
    out_apps = []
    for a in apps:
        iso = datetime.fromtimestamp(a["mtime"], tz=timezone.utc).isoformat()
        ver = {
            "version": a["version"],
            "date": iso,
            "downloadURL": f"{base}/{quote(a['file'])}",
            "size": a["size"],
            "buildVersion": str(a["version_code"]),
            "sha256": a["sha256"],
        }
        if a["min_sdk"]:
            ver["minOSVersion"] = a["min_sdk"]  # Android API level
        if a.get("bundle"):
            ver["bundleType"] = a["bundle"].lstrip(".")  # xapk / apks / apkm (split APK)
        out_apps.append({
            "name": a["name"],
            "bundleIdentifier": a["package"],
            "developerName": cfg.get("developer_default", ""),
            "subtitle": a["package"],
            "localizedDescription": f"{a['name']} (package: {a['package']}, minSdk {a['min_sdk'] or '?'})",
            "iconURL": f"{base}/icons/{a['package']}.png",
            "tintColor": cfg.get("tint_color", "3B82F6"),
            "category": cfg.get("category_default", "other"),
            "screenshotURLs": [],
            "versions": [ver],
            "version": ver["version"],
            "versionDate": iso,
            "versionDescription": "",
            "downloadURL": ver["downloadURL"],
            "size": a["size"],
        })
    doc = {
        "name": cfg["source_name"],
        "identifier": cfg["source_identifier"],
        "subtitle": cfg.get("source_subtitle", ""),
        "description": cfg.get("source_description", ""),
        "sourceURL": f"{base}/{json_path}",
        "apps": out_apps,
        "news": [],
    }
    if cfg.get("source_icon_url"):
        doc["iconURL"] = cfg["source_icon_url"]
    return doc


# --------------------------------------------------------------------------
# icons
# --------------------------------------------------------------------------

_ICON_RE = re.compile(r"^res/(mipmap|drawable)[^/]*/(ic_launcher|icon|app_icon|ic_app)[^/]*\.(png|webp)$", re.I)


_icon_lock = threading.Lock()
_icon_neg: set[str] = set()   # 描画不能と分かった (package, mtime) は再計算しない


def _icon_cache_dir(cfg: dict) -> Path:
    return Path(cfg.get("cache_dir") or (Path(cfg["apk_dir"]) / ".cache")) / "icons"


def get_icon(cfg: dict, package: str) -> tuple[bytes, str] | None:
    apps = dedupe_latest(scan_apks(cfg))
    a = next((x for x in apps if x["package"] == package), None)
    if a is None:
        return None
    key = f"{package}-{int(a['mtime'])}-{a['size']}"
    cdir = _icon_cache_dir(cfg)
    cached = cdir / f"{key}.png"
    try:
        return cached.read_bytes(), "image/png"
    except OSError:
        pass
    if key in _icon_neg:
        return None
    apk_path = Path(cfg["apk_dir"]) / a["file"]
    res = None
    with _icon_lock, tempfile.TemporaryDirectory(prefix="apkicon-") as td:  # aapt2 / 描画は重いので直列化
        if a.get("bundle"):  # バンドルはベース APK を取り出して処理
            try:
                apk_path = _extract_entry(apk_path, a["base_entry"], Path(td))
            except Exception as e:
                print(f"bundle extract failed for {package}: {e}", file=sys.stderr)
                return None
        if apk_icon is not None and _AAPT2:
            try:
                res = apk_icon.render_icon(apk_path, _AAPT2, a.get("icon_path"))
            except Exception as e:
                print(f"icon render failed for {package}: {e}", file=sys.stderr)
        if res is None:
            res = _loose_icon(apk_path, a.get("icon_path"))
        if res is None:
            _icon_neg.add(key)
            return None
        data, ctype = res
        if ctype == "image/png":
            try:
                cdir.mkdir(parents=True, exist_ok=True)
                for old in cdir.glob(f"{package}-*.png"):
                    old.unlink(missing_ok=True)
                cached.write_bytes(data)
            except OSError:
                pass
    return data, ctype


def _loose_icon(apk: Path, path: str | None) -> tuple[bytes, str] | None:
    """aapt2 / 合成が使えない場合: res 内の ic_launcher 系 PNG のうち最大のもの"""
    try:
        with zipfile.ZipFile(apk) as z:
            if not path or path not in z.namelist() or path.endswith(".xml"):
                cands = [i for i in z.infolist() if _ICON_RE.match(i.filename)]
                if not cands:
                    return None
                path = max(cands, key=lambda i: i.file_size).filename
            data = z.read(path)
    except Exception:
        return None
    return data, ("image/webp" if path.lower().endswith(".webp") else "image/png")


# --------------------------------------------------------------------------
# HTTP server
# --------------------------------------------------------------------------

class _Handler(SimpleHTTPRequestHandler):
    cfg: dict = {}

    def __init__(self, *args, **kwargs):
        super().__init__(*args, directory=self.cfg["apk_dir"], **kwargs)

    def log_message(self, format, *args):
        sys.stderr.write(f"[{self.log_date_time_string()}] {self.address_string()} {format % args}\n")

    def do_GET(self):
        if not self._dynamic(False):
            super().do_GET()

    def do_HEAD(self):
        if not self._dynamic(True):
            super().do_HEAD()

    def _dynamic(self, head: bool) -> bool:
        p = self.path.split("?", 1)[0]
        json_path = "/" + self.cfg.get("json_path", "altsource.json").lstrip("/")
        if p.rstrip("/") in ("", json_path):
            self._json(head)
            return True
        if p.startswith("/icons/"):
            rest = p[len("/icons/"):]
            if rest.endswith(".png"):
                rest = rest[:-4]
            if rest and re.fullmatch(r"[A-Za-z0-9._-]+", rest):
                self._icon(rest, head)
                return True
        return False

    def _json(self, head: bool):
        try:
            doc = build_altsource(self.cfg, dedupe_latest(scan_apks(self.cfg)))
            body = json.dumps(doc, ensure_ascii=False, indent=2).encode("utf-8")
        except Exception as e:
            self.send_error(500, f"altsource generation failed: {e}")
            return
        self.send_response(200)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-cache")
        self.send_header("Access-Control-Allow-Origin", "*")
        self.end_headers()
        if not head:
            self.wfile.write(body)

    def _icon(self, package: str, head: bool):
        try:
            res = get_icon(self.cfg, package)
        except Exception as e:
            self.send_error(500, f"icon failed: {e}")
            return
        if res is None:
            self.send_error(404, f"no icon for {package}")
            return
        data, ctype = res
        self.send_response(200)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "public, max-age=3600")
        self.send_header("Access-Control-Allow-Origin", "*")
        self.end_headers()
        if not head:
            self.wfile.write(data)


class _Server(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True


def _load_config(path: str) -> dict:
    cfg = json.loads(Path(path).read_text("utf-8"))
    for k in ("apk_dir", "base_url", "source_name", "source_identifier"):
        if not cfg.get(k):
            raise SystemExit(f"config missing required key: {k}")
    if not Path(cfg["apk_dir"]).is_dir():
        raise SystemExit(f"apk_dir not found: {cfg['apk_dir']}")
    return cfg


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(description=__doc__.strip().splitlines()[0])
    ap.add_argument("config")
    ap.add_argument("--check", action="store_true", help="emit JSON to stdout and exit")
    args = ap.parse_args(argv[1:])
    cfg = _load_config(args.config)
    _Handler.cfg = cfg
    if args.check:
        json.dump(build_altsource(cfg, dedupe_latest(scan_apks(cfg))), sys.stdout, ensure_ascii=False, indent=2)
        sys.stdout.write("\n")
        return 0
    bind, port = cfg.get("listen_bind", "0.0.0.0"), int(cfg.get("listen_port", 8990))
    with _Server((bind, port), _Handler) as httpd:
        print(f"APK AltSource serving on {bind}:{port} (apk_dir={cfg['apk_dir']}, "
              f"metadata={'aapt2' if _AAPT2 else 'builtin AXML'}, "
              f"icon-compose={'on' if (apk_icon and _AAPT2) else 'off'})", file=sys.stderr, flush=True)
        try:
            httpd.serve_forever()
        except KeyboardInterrupt:
            pass
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
