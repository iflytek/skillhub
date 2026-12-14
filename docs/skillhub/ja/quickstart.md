# クイックスタート：スキルをインストールして使う

[English](../en/quickstart.md) · [简体中文](../quickstart.md) · 日本語

Codex で開くプロジェクトのルートで作業します。Node.js 18 以降と npm を用意してください。公開スキルは既定のレジストリから取得できます。

1. `npm install -g @astron-team/skillhub` で CLI をインストールし、`skillhub search pdf` で PDF 用スキルを検索します。
2. 検索結果からスキルの座標をコピーし、`skillhub install @team/example-skill --scope project --agent codex` の `@team/example-skill` と置き換えます。
3. 同じプロジェクトを Codex で開き、スキル名を指定してサンプルファイルを処理し、出力を説明と照らし合わせます。

![レジストリ選択、ファイルの配置、エージェントによる読み込み、実行結果の確認](/diagrams/first-install-flow-en.svg)

各段階で確認できる結果が異なります。問題が起きた段階を特定してから対処します。springdoc が有効なデプロイでは `/swagger-ui/index.html` に API リファレンスがあります。CLI が使う `/api/cli/v1/*` には Web UI と同じ権限と監査が適用されます。[DeepSeek Harness Web 向けプラグインのクイックスタート（英語）](https://github.com/iflytek/skillhub/blob/main/plugins/dsh/QUICKSTART.md#english)

## 1. CLI をインストールしてレジストリを選ぶ

```bash
npm install -g @astron-team/skillhub
skillhub version
```

`SkillHub CLI` とバージョンが表示されることを確認します。コマンドが見つからない場合は、npm のグローバル実行ファイルディレクトリが現在の `PATH` に含まれているかを確認してください。

既定のレジストリは `https://skill.xfyun.cn` です。セルフホスト環境では、例のホスト名を実際のインスタンスの URL に置き換えます。

```bash
export SKILLHUB_REGISTRY=https://skillhub.example.com
```

```powershell
$env:SKILLHUB_REGISTRY="https://skillhub.example.com"
```

設定の優先順は、コマンドの `--registry`、環境変数 `SKILLHUB_REGISTRY`、ローカル設定、既定値です。レジストリが異なる同名スキルは取得元も異なります。

## 2. 検索してスキルを確認する

```bash
skillhub search pdf
```

結果の名前空間、スラッグ、最新版、概要を確認します。対象と同じレジストリの詳細画面で用途、公開範囲、依存関係を確認し、実際の座標をコピーしてください。公開スキルはログインせずに検索・インストールできます。

制限付きのスキルを利用するには、対象レジストリにログインして権限を確認します。

```bash
skillhub login
skillhub whoami
```

保存済みトークンなどがなければデバイス認証が始まります。表示された URL を開き、デバイスコードを確認します。ブラウザーを開けない端末では `skillhub login --no-open` を利用できます。`whoami` でレジストリとアカウントを確認してください。[アカウントとアクセストークン（英語）](../en/guide/account-access.md)

## 3. インストールしてファイルと記録を確認する

プロジェクトのルートで、プレースホルダーを実際の座標に置き換えて実行します。

```bash
skillhub install @team/example-skill --scope project --agent codex
skillhub list --agent codex --json
```

Codex のプロジェクトスコープでは、`.codex/skills/<slug>/SKILL.md` が存在し、一覧の座標、`agent`、`installDir` が一致することを確認します。`status=ok` は記録されたディレクトリの存在を示します。対象プロジェクトは `installDir` で確認してください。Claude Code を使う場合は `--agent claude-code` とし、プロジェクトスコープでは `.claude/skills/<slug>/` に配置されます。`--scope user` の配置先はホームディレクトリ配下です。

## 4. エージェントに読み込ませて実行する

同じプロジェクトを開き、必要に応じてスキルを再読み込みするかセッションを開き直します。利用可能なスキルに目的の名前が表示されたら、`SKILL.md` の `name` に従って、入力・作業内容・期待する出力を指定します。スキルの指示に沿う結果が得られたかを確認してください。ツール、認証、その他の依存関係は実行環境で準備します。[Skill Suite（英語）](../en/guide/skill-suites.md)

## 5. CLI が無効な引数を拒否することを確認する

```bash
skillhub install @team/example-skill --scope invalid --agent codex
```

この例は、ダウンロード前に終了コード 5 と `Error: --scope must be "user" or "project"` を返します。通常のインストールでは `--scope project` と実際のスキル座標を指定してください。

## 問題を切り分ける

| 症状 | 確認すること |
| --- | --- |
| 検索結果に対象がない | 同じレジストリの公開状態、座標、アカウント権限。 |
| インストール先が既にある | `skillhub list --agent codex --json` の `installDir` と既存の `SKILL.md`。出所を調べてから対象プロジェクトやスコープを選び直します。 |
| エージェントに表示されない | 開いているプロジェクト、`agent`、`installDir`、`status`。一致したらエージェント側で再読み込みします。 |
| スキルは見えるが実行に失敗する | `SKILL.md` が求める入力、外部ツール、認証、実行時のエラー。 |

## 更新と次のステップ

更新計画を読んでから適用します。

```bash
skillhub upgrade @team/example-skill --check
skillhub upgrade @team/example-skill
```

[CLI リファレンス（英語）](../en/guide/cli.md) · [ドキュメント案内（英語）](../en/guide/index.md) · [Spark-X2.6-4B GGUF で試す](https://huggingface.co/XHToken/Spark-X2.6-4B-GGUF)
