# AL-SMILEPATCH

Android アプリ「ニコニコ動画」の各動作を良いものに変更するための [Morphe](https://morphe.software) パッチです。

Morphe にソースを追加するには:  
https://morphe.software/add-source?github=AioiLight/AL-SMILEPATCH  

## 免責事項

GPL ライセンスの通り、このプロジェクトの成果物は現状のまま提供され、いかなる正確性、完全性、安全性も保証できません。

また、パッチしたことによって生じた、いかなる損害 (ハードウェア・ソフトウェアの損害、アカウントの BAN や精神的なダメージなども含まれますが、これらに限定されません) に関しても責任を負いません。

※ このプロジェクトは、主に初期の開発にて Vibecoded されています。

## 機能一覧

- Enable background play and PiP - ピクチャーインピクチャーをバックグラウンドで使えるようにします
- Force PiP mode - ホーム画面に戻った時などに、ピクチャーインピクチャーにします
- Long press for 2x speed - 再生画面を長押ししたとき、倍速で再生するようにします
- Show toast on startup - 起動時にトーストを表示して、パッチが当たっていることを確認できるようにします
- Smooth comment rendering - 流れるコメントの滑らかさを向上させます
- Swipe to fullscreen - 再生画面を上にスワイプして横画面にしたり、下にスワイプして縦画面に戻ったりできるようにします
- Comment multiplier - コメントを 1〜30 倍に増量します。再生画面のコメント表示/非表示ボタンを長押しすると、その場で倍率を変更できます
- GmsCore support (microG RE 対応) - 非 root 環境では、パッチ済みアプリのパッケージ名を変更し、[microG RE](https://github.com/MorpheApp/MicroG-RE) を Google Play Services の代わりに使えるようにします。Firebase App Check (Play Integrity プロバイダー) も microG RE 経由で動作するよう、元アプリのパッケージ名・署名のスプーフィング情報をマニフェストに追加します。root マウントモードでインストールする場合は、このパッチは適用されず本家の Google Play Services をそのまま使います

他にもあるかも……？

## 既知の問題

- 非 root 環境 (標準インストール) では microG RE の導入が必要です。「GmsCore support」パッチ適用後のアプリを起動すると、microG RE が無い場合はダウンロードページへ誘導します。microG RE の設定で「SafetyNet 許可 (デバイス認証)」を有効にすると、Firebase App Check が動作します
- push 通知 (ニコニコ通知) は microG RE 環境では動作しない可能性があります (FCM 登録ヘッダーはスプーフィング済みですが、microG の push 実装に依存します)
- 実機での動作確認はまだ進行中です。root マウントモード (本家 GMS) でのみ動作確認済みです

## ビルド方法

```bash
./gradlew buildAndroid
# for Windows
.\gradlew.bat buildAndroid
```
