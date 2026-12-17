# ロジックチャートの Android アプリ(g202612171614 ④ アプリ化 g①)

- 中身=サイトの再生ページ(ルートの logic_chart.html)をそのまま同梱した Capacitor の Android アプリ。見た目・動きはサイトと同じ。
- APK は GitHub の Actions で作る: Actions タブ → 「APKを作る」 → Run workflow。できた APK は Releases に付く。
- カード本文(data.json)・音声・過去問の文章は入れない(スマホで取り込む)。
- 署名は仮の鍵(デバッグ)。鍵・トークンはここに置かない。
