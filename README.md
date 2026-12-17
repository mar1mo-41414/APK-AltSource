# APK-AltSource

指定ディレクトリの APK を **AltSource 形式** (AltStore / SideStore / LiveContainer と同じ JSON) で配布するサーバと、
そのソースから APK を閲覧・インストールする Android アプリ (LiveContainer 風 UI) のセットです。
iOS 向けの IPA 配布鯖の Android 版にあたります。

```
server/   Python の配布鯖 (APK / xapk / apks / apkm を置くだけ)
android/  Kotlin + Jetpack Compose のクライアントアプリ
```

## できること

- ディレクトリに APK を置くだけで、アプリ名・バージョン・アイコン付きのソースを配信
- split APK バンドル (`.xapk` / `.apks` / `.apkm`) に対応。端末に合う分割だけを選んで一括インストール
- 適応型アイコンもサーバ側で合成して表示
- クライアントは「インストール / 更新 / 開く」を、インストール済みの versionCode と比較して出し分け
- ダウンロード時に sha256 を検証

## 使い方

### サーバ

```bash
cd server
cp config.example.json config.json   # apk_dir / base_url などを編集
bash scripts/install.sh               # venv 作成 + systemd ユーザーサービスで常駐
```

`apk_dir` に APK を置き、クライアントで `<base_url>/altsource.json` をソースとして追加します。
メタデータ抽出には `aapt2` を推奨します (`apt install aapt`)。無くても動きますが、アプリ名がファイル名になります。

| config key | 意味 | 既定 |
|---|---|---|
| `apk_dir` | APK ディレクトリ | (必須) |
| `base_url` | クライアントから見える URL prefix | (必須) |
| `source_name` / `source_identifier` | ソース名 / 識別子 | (必須) |
| `listen_bind` / `listen_port` | bind | `0.0.0.0` / `8990` |
| `cache_dir` | メタデータ・アイコンのキャッシュ | `apk_dir/.cache` |

### アプリ

[Releases](../../releases) に `APKInstaller-vX.X.X.apk` があります。自分でビルドする場合:

```bash
cd android
echo "sdk.dir=$HOME/Android/Sdk" > local.properties   # SDK の場所
./gradlew assembleDebug    # app/build/outputs/apk/debug/app-debug.apk
```

初回は「不明なアプリのインストール」の許可が必要です (設定タブから開けます)。

## 注意

- HTTP 認証はありません。LAN 内か、前段のリバースプロキシで制御してください。
- `.xapk` の OBB (追加データ) はインストールされません。分割はすべて同じ署名である必要があります。
- 自分が配布してよい APK だけを置いてください。

技術的な背景は [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) を参照してください。

## ライセンス

MIT
