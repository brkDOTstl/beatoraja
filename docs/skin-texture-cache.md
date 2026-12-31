# スキン画像のテクスチャを使い回す

`-Dbeatoraja.skinTextureCacheMB=N`（Gradleでは `-PskinTextureCacheMB=N`）で、使っていないテクスチャを最大N MBまで残す。
ゲーム本体（`MainController.create()`）では未指定時の既定値を 512 MB に設定する（0 を指定すると空きキャッシュを無効化できる）。

## 仕組み（`SkinTextureCache`）

- 通常の画面遷移では `Texture.dispose()` で GL ハンドルを空きキャッシュへ移し、次に同じ Pixmap から作る `Texture` が引き継ぐ。
- ゲーム内メニューからの同スキン再読み込み（`SkinLoader.loadLiveReload`）では、旧スキンがロールバック用に生存したまま新スキンを準備するため、変更されていない不変 Pixmap の GL テクスチャを参照カウントで一時共有する。
  - `PixmapResourcePool.existsFresh` がファイルの更新時刻とサイズを照合するため、未変更の画像は `SkinImagePrefetcher` でのデコード自体をスキップし、GPU への再転送も行わない。
  - 候補スキンの読み込みに失敗してロールバックされた場合、旧スキンのテクスチャとサンプラー設定（フィルタ・ラップ）がそのまま復元される。
- 上限を超えたら、解放が古いものから削除する。Pixmap が解放された画像のテクスチャは、スキンの読み込み後に `trim()` で削除する。
- 練習モードなどのプレビューの読み込み（`loadPracticePreview`）は対象外。

## 前もって転送する（既定で有効）

使い回しとは別に、決定画面の間にプレイ用スキンのテクスチャを転送しておく（`SkinPreloader`）。上限の設定に関係なく働く。

- 前回の読み込みで使った画像を `cache/skin-files.txt` に記録しておき、決定画面で作業スレッドがデコードする。
- デコードが済んだ画像を、描画スレッドが 1 MB ずつ、1 フレームの約 1 割（0.5〜2 ms）の時間で転送する。
- 次のスキンの読み込みが引き継ぐ。途中のものは残りだけを転送し、使われなかったものは読み込み後に削除する。

`-Dbeatoraja.skinPreload=false`（Gradle では `-PskinPreload=false`）で無効になる。転送した分は JFR の `texture-prepare`、再利用は `texture-reuse` に出る。
