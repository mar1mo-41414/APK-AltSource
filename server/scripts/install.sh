#!/bin/bash
# systemd user service として APK AltSource サーバを常駐させる。
# 前提: python3.12 (venv 付き), aapt2 (apt install aapt / アイコン合成とアプリ名取得に必要)
#       config.json は server/ に置く (config.example.json をコピーして編集)
# 依存 (Pillow / cairosvg) はプロジェクト内 .venv に入れる。システム Python には触れない。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CONFIG="$ROOT/config.json"
UNIT_DST="$HOME/.config/systemd/user/apk-altsource.service"
VENV="$ROOT/.venv"
[ -f "$CONFIG" ] || { echo "ERROR: $CONFIG が無い。config.example.json をコピーして編集" >&2; exit 1; }
command -v aapt2 >/dev/null || echo "WARN: aapt2 が無い。アプリ名取得とアイコン合成が無効になる (apt install aapt)" >&2

[ -x "$VENV/bin/python" ] || python3.12 -m venv "$VENV"
"$VENV/bin/python" -m pip install -q -U pip
"$VENV/bin/python" -m pip install -q -r "$ROOT/requirements.txt"
PY="$VENV/bin/python"

"$PY" "$ROOT/apk_altsource_serve.py" --check "$CONFIG" > /dev/null
mkdir -p "$HOME/.config/systemd/user"
sed -e "s|__ROOT__|${ROOT}|g" -e "s|__PYTHON__|${PY}|g" "$ROOT/systemd/apk-altsource.service" > "$UNIT_DST"
if ! loginctl show-user "$USER" 2>/dev/null | grep -q "Linger=yes"; then
  echo "[systemd] enabling lingering so the service starts at boot"
  loginctl enable-linger "$USER" || sudo loginctl enable-linger "$USER" || true
fi
systemctl --user daemon-reload
systemctl --user enable apk-altsource.service
systemctl --user restart apk-altsource.service
sleep 1
systemctl --user --no-pager --lines=10 status apk-altsource.service || true
