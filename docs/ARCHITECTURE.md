# 仕組みと技術メモ

## JSON 形式

AltSource JSON (`apps[]` の `versions[]` + 旧形式のトップレベル項目) を、Android 向けに次のように使います。

| フィールド | Android での意味 |
|---|---|
| `bundleIdentifier` | パッケージ名 |
| `buildVersion` | versionCode (文字列) |
| `minOSVersion` | minSdk (API level) |
| `sha256` | ファイル全体のハッシュ |
| `bundleType` | バンドルのときのみ `xapk` / `apks` / `apkm` |

同じパッケージは最新の versionCode だけを掲載します。

## サーバ

- Python 標準ライブラリの HTTP サーバ。アイコン合成にだけ Pillow と cairosvg を使います。
- メタデータは `aapt2 dump badging`。無い場合は内蔵のバイナリ AXML パーサで package / version / minSdk のみ取得します。
- キャッシュ: `cache_dir/meta.v2.json` (キー = ファイル名、mtime + size で検証、sha256 を含む)、
  `cache_dir/icons/<package>-<mtime>-<size>.png`。初回の走査は sha256 と aapt2 で重く、以降は速くなります。

### アイコン合成 (`apk_icon.py`)

適応型アイコンの実体は XML (`adaptive-icon`) で、そのままでは画像として配信できないため、サーバ側で合成します。

1. `aapt2 dump resources` (リソース ID → ファイル / 色) と `aapt2 dump xmltree` の出力を自前でパース
2. VectorDrawable を SVG に変換し cairosvg で描画
   (group / clip-path / グラデーション / `inset` / `layer-list` / `shape` / 色参照 `@0x..` `@color/名` `@android:color/white`)
3. 背景 + 前景 (108dp) を重ね、中央 72dp を切り出して 256px の PNG にする (角丸なし。クライアントが丸める)
4. 未対応要素は例外にして中途半端な絵を出さず、古い端末向けの PNG にフォールバック

落とし穴:
- 難読化 APK は res の画像が拡張子も `type=` も持たない → マジックバイトで判定
- 色が hex ID ではなく `@color/名前` の別名参照のことがある
- `inset` の `0.16%` は 16% (分数で出力される)

未対応: sweep グラデーション、trimPath、テーマ属性色、`<rotate>` / `<scale>` など。
該当する APK は 404 になり、アプリ側は頭文字のプレースホルダを出します。

## split APK バンドル

| 形式 | ベース | 分割 | メタ情報 |
|---|---|---|---|
| bundletool `.apks` | `splits/base-master*.apk` | `splits/base-<token>.apk` | `toc.pb` |
| APKPure `.xapk` | `<pkg>.apk` | `config.<token>.apk`、機能分割は `config.` 無しの名前もある | `manifest.json` |
| APKMirror `.apkm` | `base.apk` | `split_config.<token>.apk` | `info.json` |

- サーバ: 分割ではないベース APK (manifest に `split` 属性が無いもの) を一時的に取り出し、メタデータとアイコンを取得します。
- クライアント (`SplitSelector`): ファイル名のトークンから ABI / 解像度 / 言語 / その他を判定します。
  - ABI: 端末の優先順で最初に存在する 1 つ
  - 解像度: 端末以上で最も近い 1 つ (無ければ最大)
  - 言語: 端末の言語 + `en`
  - ベース・機能分割・`master` 系は常に入れる。`standalones/` `instant/` `asset-slices/` は無視
- ZIP は展開せず、選んだエントリを PackageInstaller のセッションへ直接ストリームします。

落とし穴:
- bundletool の `.apks` には `base-master.apk` と `base-master_2.apk` があり、これは **SDK 別バリアント**
  (例: master = SDK 26-28、master_2 = SDK 29+)。両方入れると
  `INSTALL_FAILED_INVALID_APK: Split null was defined multiple times` になる。
  `toc.pb` の `Variant.targeting.sdk_version_targeting` を読んで端末の SDK に合う 1 つだけを使う (`BundleToc`)。
- mipmap は bundletool が master に残すため、解像度分割を作るには通常の `drawable-*dpi` が必要。
- APKPure の xapk は、既に端末向けに ABI / 解像度 / 言語を絞って配布されていることが多い。

## アプリ

- Jetpack Compose (Material3)、Coil、minSdk 26。UI は黒背景・青いカード・ピル型タブバーの LiveContainer 風。
- インストールは PackageInstaller セッション + 結果受信用の BroadcastReceiver。
- 更新判定は versionCode の比較。同じ versionCode のアプリは「更新」にならないので、配布時は versionCode を上げる。
- 署名: 環境変数 `RELEASE_KEYSTORE` (+ `RELEASE_KEYSTORE_PASSWORD` / `RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD`) があればその鍵、
  無ければ debug 鍵で署名します。**鍵が変わると既存インストールの上書き更新ができなくなる**ので、リリースでは同じ鍵を使い続けてください。

## リリース手順

1. `android/app/build.gradle.kts` の `versionCode` を上げ、`versionName` を新しい版にする
2. コミットして push
3. `git tag vX.Y.Z && git push origin vX.Y.Z`

タグ push で GitHub Actions (`.github/workflows/release.yml`) が、タグと `versionName` の一致確認 → 単体テスト →
署名付き release APK のビルド → Releases に `APKInstaller-vX.Y.Z.apk` を添付、まで行います。
署名鍵は Secrets (`RELEASE_KEYSTORE_BASE64` / `RELEASE_KEYSTORE_PASSWORD` / `RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD`) で渡します。
未設定でも debug 鍵でビルドされます (フォークなど)。
- 単体テスト: `SplitSelectorTest` / `BundleTocTest` (`./gradlew :app:testDebugUnitTest`)。

## 検証方法

- Android エミュレータ (API 35) で、使い捨てのテストアプリを bundletool で分割した 3 形式のバンドルと、
  APKPure 実物の xapk をインストールして確認しました。
- 注意: エミュレータと実機が同時に接続されていると adb が `more than one device` になります。`adb -s <serial>` を指定してください。
