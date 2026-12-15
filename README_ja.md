# SkillHub

[English](README.md) · [简体中文](README_zh.md) · 日本語

SkillHub は、組織やチームでエージェント用のスキルパッケージを公開、検索、管理できる、セルフホスト型のオープンソースレジストリです。自社の環境に導入し、チームごとに名前空間やアクセス権を設定できます。

## はじめに

- [クイックスタート](docs/skillhub/ja/quickstart.md) で起動、ログイン、検索、インストール、公開まで試せます。
- [ユーザーガイド（英語）](docs/skillhub/en/guide/cli.md) で CLI の設定と使い方を確認できます。
- [開発者向けドキュメント（中国語）](docs/skillhub/index.md) にアーキテクチャ、API、開発、運用に関する資料があります。
- [FAQ（英語）](docs/skillhub/en/faq.md) にデプロイとトラブルシューティングの情報があります。

## 主な機能

- **セルフホスト**。組織のインフラで運用し、社内向けのスキルを管理できます。
- **公開とバージョン管理**。スキルを名前空間に公開し、バージョンとタグを指定できます。
- **検索**。全文検索や名前空間などの絞り込みを利用できます。検索結果には閲覧権限のあるスキルが表示されます。
- **チームでの管理**。名前空間、ロール、公開ポリシー、承認フローを設定できます。
- **CLI と REST API**。スキルの検索、インストール、公開を行えます。既存の ClawHub ワークフローでは互換機能を利用できます。
- **認証とストレージ**。API トークンによるアクセスや、環境に応じたストレージ構成を利用できます。

SkillHub は iFLYTEK の Astron オープンソースエコシステムの一部です。公開したスキルは、対応する実行環境から利用できます。Astron Agent については [プロジェクトのドキュメント](https://github.com/iflytek/astron-agent) を参照してください。

## コントリビュート

実際に役立ったスキルを共有する場合は、解決した課題と利用手順を添えてください。[Issue](https://github.com/iflytek/skillhub/issues) で相談するか、[コントリビューションガイド（英語）](CONTRIBUTING.md) を確認して PR を送ってください。

[ディスカッション](https://github.com/iflytek/skillhub/discussions) · [リリース](https://github.com/iflytek/skillhub/releases) · [Apache License 2.0](LICENSE)
