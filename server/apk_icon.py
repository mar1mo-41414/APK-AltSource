"""APK のランチャーアイコンを PNG にして取り出す。

優先順位:
  1. 通常の PNG/WebP アイコン (aapt2 badging が指すパス)
  2. 適応型アイコン (adaptive-icon) / ベクター等の XML を合成して描画
     - 背景 + 前景レイヤを重ね、中央 72/108 を切り出す (角丸は付けない。クライアント側で丸める)
     - 対応: PNG/WebP, 色, VectorDrawable (path/group/clip-path/グラデーション), inset,
       layer-list, shape(solid), bitmap
     - 未対応の要素に当たったら描画を諦める (中途半端な絵は出さない)
  3. 同じリソースの古い端末向け PNG (mipmap-*dpi の ic_launcher 等) のうち最大のもの

依存: aapt2 (必須), Pillow, cairosvg (ベクター描画)。
"""
from __future__ import annotations

import io
import re
import subprocess
import zipfile
from dataclasses import dataclass, field
from pathlib import Path
from xml.sax.saxutils import quoteattr

try:
    from PIL import Image
except Exception:  # pragma: no cover
    Image = None  # type: ignore
try:
    import cairosvg
except Exception:  # pragma: no cover
    cairosvg = None  # type: ignore

OUT_SIZE = 256                       # 出力の一辺 (px)
LAYER_SIZE = OUT_SIZE * 108 // 72    # 適応型アイコンのレイヤは 108dp、見える範囲は中央 72dp


class Unsupported(Exception):
    """この APK のアイコンは (今の実装では) 描画できない"""


# --------------------------------------------------------------------------
# aapt2 出力のパース
# --------------------------------------------------------------------------

def _aapt(aapt2: str, *args: str) -> str:
    r = subprocess.run([aapt2, *args], capture_output=True, text=True, timeout=120)
    if r.returncode != 0:
        raise Unsupported(f"aapt2 failed: {r.stderr.strip()[:200]}")
    return r.stdout


_DENSITY_ORDER = {"ldpi": 1, "mdpi": 2, "hdpi": 3, "xhdpi": 4, "xxhdpi": 5, "xxxhdpi": 6,
                  "": 3, "nodpi": 3, "anydpi": 0, "tvdpi": 3}


def _density_rank(config: str) -> int:
    for tok in config.split("-"):
        if tok in _DENSITY_ORDER:
            return _DENSITY_ORDER[tok]
    return 3


# framework (android.R.color.*) の代表的な色。値は android-35 の public.xml より
FRAMEWORK_COLORS = {
    0x01060000: "#ffaaaaaa", 0x0106000b: "#ffffffff", 0x0106000c: "#ff000000",
    0x0106000d: "#00000000", 0x0106000e: "#ff000000", 0x0106000f: "#ffffffff",
}
_FRAMEWORK_NAMES = {"color/darker_gray": 0x01060000, "color/white": 0x0106000b, "color/black": 0x0106000c,
                    "color/transparent": 0x0106000d, "color/background_dark": 0x0106000e,
                    "color/background_light": 0x0106000f}


@dataclass
class ResEntry:
    config: str
    value: str          # "#ffaabbcc" / "@0x7f..." / 実ファイルパス
    is_file: bool
    ftype: str = ""     # PNG / XML / ...


class ResTable:
    """`aapt2 dump resources` を id -> エントリ列 に直したもの"""

    _HEAD = re.compile(r"^\s*resource (0x[0-9a-f]{8}) (\S+)")
    _FILE = re.compile(r"^\s*\(([^)]*)\) \(file\) (\S+)(?: type=(\w+))?")
    _VAL = re.compile(r"^\s*\(([^)]*)\) (.+)$")

    def __init__(self, text: str):
        self.by_id: dict[int, list[ResEntry]] = {}
        self.names: dict[int, str] = {}
        self.by_file: dict[str, int] = {}
        self.by_name: dict[str, int] = {}
        cur: int | None = None
        for line in text.splitlines():
            m = self._HEAD.match(line)
            if m:
                cur = int(m.group(1), 16)
                self.names[cur] = m.group(2)
                self.by_name.setdefault(m.group(2), cur)
                self.by_id[cur] = []
                continue
            if cur is None:
                continue
            m = self._FILE.match(line)
            if m:
                self.by_id[cur].append(ResEntry(m.group(1), m.group(2), True, m.group(3) or ""))
                self.by_file.setdefault(m.group(2), cur)
                continue
            m = self._VAL.match(line)
            if m:
                self.by_id[cur].append(ResEntry(m.group(1), m.group(2).strip(), False))

    def rid_of(self, ref: str) -> int:
        """`@0x7f...` / `@color/name` / `@android:color/name` -> リソースID"""
        ref = ref.strip()
        if ref.startswith("@0x"):
            return int(ref[1:], 16)
        if ref.startswith("@android:"):
            rid = _FRAMEWORK_NAMES.get(ref[len("@android:"):])
            if rid is not None:
                return rid
        elif ref.startswith("@") and ref[1:] in self.by_name:
            return self.by_name[ref[1:]]
        raise Unsupported(f"reference {ref!r}")

    def color_or_none(self, rid: int, depth: int = 0) -> str | None:
        """色リソースなら "#aarrggbb"、色でなければ None (別名は辿る)"""
        if rid in FRAMEWORK_COLORS:
            return FRAMEWORK_COLORS[rid]
        if depth > 8:
            raise Unsupported("alias loop")
        for e in self.by_id.get(rid, []):
            if e.is_file:
                continue
            if e.value.startswith("#"):
                return e.value
            if e.value.startswith("@"):
                return self.color_or_none(self.rid_of(e.value), depth + 1)
        return None

    def color(self, rid: int) -> str:
        c = self.color_or_none(rid)
        if c is None:
            raise Unsupported(f"color 0x{rid:08x} unresolved")
        return c

    def best_file(self, rid: int) -> ResEntry:
        """画像なら最大密度の PNG/WebP、無ければ XML"""
        files = [e for e in self.by_id.get(rid, []) if e.is_file]
        if not files:
            # 参照の参照
            for e in self.by_id.get(rid, []):
                if e.value.startswith("@"):
                    return self.best_file(self.rid_of(e.value))
            raise Unsupported(f"resource 0x{rid:08x} has no file")
        # 難読化/最適化で拡張子もタイプ表記も無いことがある → XML 以外は画像として扱う
        rasters = [e for e in files if e.ftype != "XML" and not e.value.lower().endswith(".xml")]
        if rasters:
            return max(rasters, key=lambda e: _density_rank(e.config))
        return files[0]

    def legacy_raster(self, file_path: str) -> str | None:
        """XML アイコンと同じリソースが持つ PNG/WebP (古い端末向け) の最大のもの"""
        rid = self.by_file.get(file_path)
        if rid is None:
            return None
        rasters = [e for e in self.by_id.get(rid, []) if e.is_file and
                   e.ftype != "XML" and not e.value.lower().endswith(".xml")]
        if not rasters:
            return None
        return max(rasters, key=lambda e: _density_rank(e.config)).value


@dataclass
class Node:
    tag: str
    attrs: dict[str, str] = field(default_factory=dict)
    children: list["Node"] = field(default_factory=list)


_E = re.compile(r"^(\s*)E: (\S+) \(line=\d+\)")
_A = re.compile(r"^(\s*)A: (.+?)(?:\(0x[0-9a-fA-F]+\))?=(.*)$")
_RAW = re.compile(r' \(Raw: ".*"\)$')


def parse_xmltree(text: str) -> Node:
    root = Node("#root")
    stack: list[tuple[int, Node]] = [(-1, root)]
    for line in text.splitlines():
        m = _E.match(line)
        if m:
            ind = len(m.group(1))
            while stack and stack[-1][0] >= ind:
                stack.pop()
            n = Node(m.group(2))
            stack[-1][1].children.append(n)
            stack.append((ind, n))
            continue
        m = _A.match(line)
        if m and stack and len(stack) > 1:
            name = m.group(2).rsplit(":", 1)[-1]
            val = _RAW.sub("", m.group(3)).strip()
            if val.startswith('"') and val.endswith('"') and len(val) >= 2:
                val = val[1:-1]
            stack[-1][1].attrs[name] = val
    if not root.children:
        raise Unsupported("empty xml")
    return root.children[0]


# --------------------------------------------------------------------------
# 値の解釈
# --------------------------------------------------------------------------

def _num(s: str | None, default: float = 0.0) -> float:
    if s is None or s == "":
        return default
    m = re.match(r"^\s*(-?[0-9]*\.?[0-9]+(?:[eE][-+]?\d+)?)", s)
    if not m:
        raise Unsupported(f"number? {s!r}")
    return float(m.group(1))


def _fraction(s: str | None) -> float:
    """`0.160000%` (= 16%) のような分数。`px/dp` 付きは未対応"""
    if s is None:
        return 0.0
    if s.endswith("%") or s.endswith("%p"):
        return _num(s)
    raise Unsupported(f"fraction? {s!r}")


def _rgba(color: str, tbl: ResTable) -> tuple[str, float]:
    """色表現 -> (#rrggbb, alpha)"""
    c = color.strip()
    if c.startswith("@"):
        c = tbl.color(tbl.rid_of(c))
    if c.startswith("?"):
        raise Unsupported("theme attr color")
    m = re.fullmatch(r"#([0-9a-fA-F]+)", c)
    if not m:
        raise Unsupported(f"color? {c!r}")
    h = m.group(1)
    if len(h) in (3, 4):                       # #RGB / #ARGB の短縮形
        h = "".join(ch * 2 for ch in h)
    if len(h) == 6:
        h = "ff" + h
    if len(h) != 8:
        raise Unsupported(f"color? {c!r}")
    return "#" + h[2:].lower(), int(h[:2], 16) / 255.0


# --------------------------------------------------------------------------
# VectorDrawable -> SVG
# --------------------------------------------------------------------------

class _Svg:
    def __init__(self, tbl: ResTable):
        self.tbl = tbl
        self.defs: list[str] = []
        self.n = 0

    def uid(self, p: str) -> str:
        self.n += 1
        return f"{p}{self.n}"

    # ---- 塗り (単色 or グラデーション) ----
    def paint(self, node: Node, attr: str) -> tuple[str, float]:
        """(svg paint, opacity)。無ければ ('none', 1)"""
        v = node.attrs.get(attr)
        if v is not None:
            col, a = _rgba(v, self.tbl)
            return col, a
        for ch in node.children:
            if ch.tag == "aapt:attr" and ch.attrs.get("name", "").endswith(attr):
                for g in ch.children:
                    if g.tag == "gradient":
                        return self.gradient(g), 1.0
                raise Unsupported("aapt:attr without gradient")
        return "none", 1.0

    def gradient(self, g: Node) -> str:
        gtype = g.attrs.get("type", "0")
        gid = self.uid("g")
        stops: list[tuple[float, str, float]] = []
        items = [c for c in g.children if c.tag == "item"]
        if items:
            for it in items:
                col, a = _rgba(it.attrs.get("color", ""), self.tbl)
                stops.append((_num(it.attrs.get("offset")), col, a))
        else:
            if "startColor" not in g.attrs or "endColor" not in g.attrs:
                raise Unsupported("gradient colors")
            sc, sa = _rgba(g.attrs["startColor"], self.tbl)
            ec, ea = _rgba(g.attrs["endColor"], self.tbl)
            stops = [(0.0, sc, sa)]
            if "centerColor" in g.attrs:
                cc, ca = _rgba(g.attrs["centerColor"], self.tbl)
                stops.append((0.5, cc, ca))
            stops.append((1.0, ec, ea))
        sx = "".join(f'<stop offset="{o}" stop-color="{c}" stop-opacity="{a}"/>' for o, c, a in stops)
        if gtype in ("0", "linear"):
            self.defs.append(
                f'<linearGradient id="{gid}" gradientUnits="userSpaceOnUse" '
                f'x1="{_num(g.attrs.get("startX"))}" y1="{_num(g.attrs.get("startY"))}" '
                f'x2="{_num(g.attrs.get("endX"))}" y2="{_num(g.attrs.get("endY"))}">{sx}</linearGradient>')
        elif gtype in ("1", "radial"):
            self.defs.append(
                f'<radialGradient id="{gid}" gradientUnits="userSpaceOnUse" '
                f'cx="{_num(g.attrs.get("centerX"))}" cy="{_num(g.attrs.get("centerY"))}" '
                f'r="{_num(g.attrs.get("gradientRadius"))}">{sx}</radialGradient>')
        else:
            raise Unsupported("sweep gradient")
        return f"url(#{gid})"

    # ---- 要素 ----
    def path(self, n: Node) -> str:
        d = n.attrs.get("pathData")
        if not d:
            return ""
        fill, fa = self.paint(n, "fillColor")
        stroke, sa = self.paint(n, "strokeColor")
        fa *= _num(n.attrs.get("fillAlpha"), 1.0)
        sa *= _num(n.attrs.get("strokeAlpha"), 1.0)
        a = [f"d={quoteattr(d)}", f'fill="{fill}"', f'fill-opacity="{fa}"']
        if n.attrs.get("fillType") in ("1", "evenOdd"):
            a.append('fill-rule="evenodd"')
        if stroke != "none":
            a += [f'stroke="{stroke}"', f'stroke-opacity="{sa}"',
                  f'stroke-width="{_num(n.attrs.get("strokeWidth"), 0.0)}"']
            cap = {"0": "butt", "1": "round", "2": "square"}.get(n.attrs.get("strokeLineCap", "0"), "butt")
            join = {"0": "miter", "1": "round", "2": "bevel"}.get(n.attrs.get("strokeLineJoin", "0"), "miter")
            a += [f'stroke-linecap="{cap}"', f'stroke-linejoin="{join}"',
                  f'stroke-miterlimit="{_num(n.attrs.get("strokeMiterLimit"), 4.0)}"']
        if "trimPathStart" in n.attrs or "trimPathEnd" in n.attrs:
            if _num(n.attrs.get("trimPathStart"), 0) != 0 or _num(n.attrs.get("trimPathEnd"), 1) != 1:
                raise Unsupported("trimPath")
        return f"<path {' '.join(a)}/>"

    def children(self, parent: Node) -> str:
        out: list[str] = []
        opened = 0
        for c in parent.children:
            if c.tag == "path":
                out.append(self.path(c))
            elif c.tag == "group":
                out.append(self.group(c))
            elif c.tag == "clip-path":
                cid = self.uid("c")
                self.defs.append(f'<clipPath id="{cid}"><path d={quoteattr(c.attrs.get("pathData", ""))}/></clipPath>')
                out.append(f'<g clip-path="url(#{cid})">')
                opened += 1
            elif c.tag == "aapt:attr":
                continue
            else:
                raise Unsupported(f"vector element {c.tag}")
        out.append("</g>" * opened)
        return "".join(out)

    def group(self, g: Node) -> str:
        px, py = _num(g.attrs.get("pivotX")), _num(g.attrs.get("pivotY"))
        tx, ty = _num(g.attrs.get("translateX")), _num(g.attrs.get("translateY"))
        rot = _num(g.attrs.get("rotation"))
        sx, sy = _num(g.attrs.get("scaleX"), 1.0), _num(g.attrs.get("scaleY"), 1.0)
        tf = (f"translate({tx + px} {ty + py}) rotate({rot}) scale({sx} {sy}) translate({-px} {-py})")
        return f'<g transform="{tf}">{self.children(g)}</g>'

    def vector(self, root: Node, w: int, h: int) -> bytes:
        vw = _num(root.attrs.get("viewportWidth"))
        vh = _num(root.attrs.get("viewportHeight"))
        if vw <= 0 or vh <= 0:
            raise Unsupported("viewport")
        if cairosvg is None:
            raise Unsupported("cairosvg not installed")
        body = self.children(root)
        alpha = _num(root.attrs.get("alpha"), 1.0)
        svg = (f'<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" '
               f'viewBox="0 0 {vw} {vh}" preserveAspectRatio="none">'
               f'<defs>{"".join(self.defs)}</defs><g opacity="{alpha}">{body}</g></svg>')
        return cairosvg.svg2png(bytestring=svg.encode("utf-8"), output_width=w, output_height=h)


# --------------------------------------------------------------------------
# Drawable -> RGBA 画像
# --------------------------------------------------------------------------

class Renderer:
    def __init__(self, apk: Path, aapt2: str, tbl: ResTable):
        self.apk, self.aapt2, self.tbl = apk, aapt2, tbl
        self.zip = zipfile.ZipFile(apk)
        self._xml_cache: dict[str, Node] = {}
        self.depth = 0

    def close(self):
        self.zip.close()

    def xml(self, path: str) -> Node:
        if path not in self._xml_cache:
            self._xml_cache[path] = parse_xmltree(_aapt(self.aapt2, "dump", "xmltree", "--file", path, str(self.apk)))
        return self._xml_cache[path]

    def raster(self, path: str, w: int, h: int) -> "Image.Image":
        try:
            im = Image.open(io.BytesIO(self.zip.read(path))).convert("RGBA")
        except Exception as e:
            raise Unsupported(f"raster {path}: {e}")
        return im.resize((w, h), Image.LANCZOS)

    def solid(self, color: str, w: int, h: int) -> "Image.Image":
        col, a = _rgba(color, self.tbl)
        r, g, b = int(col[1:3], 16), int(col[3:5], 16), int(col[5:7], 16)
        return Image.new("RGBA", (w, h), (r, g, b, round(a * 255)))

    def ref(self, value: str, w: int, h: int) -> "Image.Image":
        """属性値 (@0x.. / #色) の drawable を描く"""
        if value.startswith("#"):
            return self.solid(value, w, h)
        if value.startswith("@"):
            rid = self.tbl.rid_of(value)
            c = self.tbl.color_or_none(rid)
            if c is not None:
                return self.solid(c, w, h)
            e = self.tbl.best_file(rid)
            if e.value.lower().endswith(".xml"):
                return self.drawable_xml(self.xml(e.value), w, h)
            return self.raster(e.value, w, h)
        raise Unsupported(f"drawable ref {value!r}")

    def drawable_xml(self, n: Node, w: int, h: int) -> "Image.Image":
        self.depth += 1
        try:
            if self.depth > 8:
                raise Unsupported("nesting")
            t = n.tag
            if t == "vector":
                png = _Svg(self.tbl).vector(n, w, h)
                return Image.open(io.BytesIO(png)).convert("RGBA")
            if t == "inset":
                l = _fraction(n.attrs.get("insetLeft", n.attrs.get("inset")))
                tp = _fraction(n.attrs.get("insetTop", n.attrs.get("inset")))
                r = _fraction(n.attrs.get("insetRight", n.attrs.get("inset")))
                b = _fraction(n.attrs.get("insetBottom", n.attrs.get("inset")))
                iw, ih = max(1, round(w * (1 - l - r))), max(1, round(h * (1 - tp - b)))
                inner = self.child_or_attr(n, iw, ih)
                canvas = Image.new("RGBA", (w, h), (0, 0, 0, 0))
                canvas.alpha_composite(inner, (round(w * l), round(h * tp)))
                return canvas
            if t == "layer-list":
                canvas = Image.new("RGBA", (w, h), (0, 0, 0, 0))
                for it in n.children:
                    if it.tag != "item":
                        continue
                    if any(k in it.attrs for k in ("left", "top", "right", "bottom", "width", "height")):
                        raise Unsupported("layer-list offsets")
                    canvas.alpha_composite(self.child_or_attr(it, w, h))
                return canvas
            if t == "shape":
                solid = next((c for c in n.children if c.tag == "solid"), None)
                if solid is None or n.attrs.get("shape", "0") not in ("0", "rectangle"):
                    raise Unsupported("shape")
                return self.solid(solid.attrs.get("color", ""), w, h)
            if t == "color":
                return self.solid(n.attrs.get("color", ""), w, h)
            if t == "bitmap":
                return self.ref(n.attrs.get("src", ""), w, h)
            raise Unsupported(f"drawable <{t}>")
        finally:
            self.depth -= 1

    def child_or_attr(self, n: Node, w: int, h: int) -> "Image.Image":
        """子要素に drawable を持つか、drawable 属性の参照を描く"""
        kids = [c for c in n.children if c.tag != "aapt:attr"]
        if kids:
            return self.drawable_xml(kids[0], w, h)
        for c in n.children:  # <aapt:attr name="android:drawable"> 内蔵
            if c.tag == "aapt:attr" and c.children:
                return self.drawable_xml(c.children[0], w, h)
        d = n.attrs.get("drawable")
        if d is None:
            return Image.new("RGBA", (w, h), (0, 0, 0, 0))
        return self.ref(d, w, h)

    # ---- アイコン全体 ----
    def icon(self, xml_path: str) -> "Image.Image":
        root = self.xml(xml_path)
        if root.tag == "adaptive-icon":
            bg = fg = None
            for c in root.children:
                if c.tag == "background":
                    bg = self.child_or_attr(c, LAYER_SIZE, LAYER_SIZE)
                elif c.tag == "foreground":
                    fg = self.child_or_attr(c, LAYER_SIZE, LAYER_SIZE)
            if bg is None and fg is None:
                raise Unsupported("empty adaptive-icon")
            canvas = bg or Image.new("RGBA", (LAYER_SIZE, LAYER_SIZE), (0, 0, 0, 0))
            if fg is not None:
                canvas = canvas.copy()
                canvas.alpha_composite(fg)
            off = (LAYER_SIZE - OUT_SIZE) // 2
            return canvas.crop((off, off, off + OUT_SIZE, off + OUT_SIZE))
        return self.drawable_xml(root, OUT_SIZE, OUT_SIZE)


# --------------------------------------------------------------------------
# 公開 API
# --------------------------------------------------------------------------

def _ctype(data: bytes) -> str:
    return "image/webp" if data[:4] == b"RIFF" and data[8:12] == b"WEBP" else "image/png"


def _is_raster(data: bytes) -> bool:
    return data[:8] == b"\x89PNG\r\n\x1a\n" or (data[:4] == b"RIFF" and data[8:12] == b"WEBP") or data[:3] == b"\xff\xd8\xff"


def render_icon(apk: Path, aapt2: str, icon_path: str | None) -> tuple[bytes, str] | None:
    """(bytes, content_type) か None。`icon_path` は aapt2 badging の最良アイコンパス。"""
    if Image is None or aapt2 is None or not icon_path:
        return None
    with zipfile.ZipFile(apk) as z:
        names = set(z.namelist())
        if icon_path in names and not icon_path.lower().endswith(".xml"):
            data = z.read(icon_path)           # 拡張子が無いことがあるので中身で判定
            if _is_raster(data):
                if data[:3] == b"\xff\xd8\xff":  # JPEG は PNG にして返す
                    buf = io.BytesIO(); Image.open(io.BytesIO(data)).convert("RGBA").save(buf, "PNG")
                    return buf.getvalue(), "image/png"
                return data, _ctype(data)
    if not icon_path.lower().endswith(".xml"):
        return None
    tbl = ResTable(_aapt(aapt2, "dump", "resources", str(apk)))
    r = Renderer(apk, aapt2, tbl)
    try:
        try:
            im = r.icon(icon_path)
            buf = io.BytesIO()
            im.save(buf, "PNG")
            return buf.getvalue(), "image/png"
        except Unsupported:
            pass
        legacy = tbl.legacy_raster(icon_path)
        if legacy and legacy in names:
            data = r.zip.read(legacy)
            if _is_raster(data):
                return data, _ctype(data)
    finally:
        r.close()
    return None
