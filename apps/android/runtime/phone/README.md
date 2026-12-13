# Phone runtime

The Android app can run Codex on the phone itself, so the phone shows up in Nuphos as a computer. `phone.ts` is the process the app starts for that. It:

- reuses the desktop runtime's tunnel client and openab config (`apps/desktop/electron/main/local-runtime`), so the backend sees the same tunnel protocol as from a desktop;
- runs Codex behind openab, with loopback proxies that give the musl Codex binary Android's DNS and CA bundle;
- links the bundled tools (node, rg, git, curl and busybox) into a PATH directory and writes an `AGENTS.md` that describes the phone to the agent;
- talks to the app over stdin and stdout (one JSON object per line). When it cannot reach Nuphos to register, it reports `{"unreachable":true}` before it stops, so the app retries instead of treating the phone as unable to run it.

`phone-lib.ts` holds the parts that do not need Android, and `test/` covers them.

```sh
bun install
bun run build   # dist/phone.cjs, which the app ships in its runtime bundle
bun run test
```

## The bundle

`bundle.mjs` assembles `bundle.zip`, which the app unpacks on the phone:

- `phone.cjs`, built from `phone.ts`;
- `rt/`, the Codex part of the desktop Local runtime for `linux-arm64` (`apps/desktop/local-runtime/prepare.mjs`, without openab, which the app ships as an executable): `adapters/codex`, its sign-in wrapper `codex-login.mjs` and a `manifest.json` that lists only Codex, with the small patches in `bundle-patches.mjs`. The other adapters, their sign-in wrappers and the desktop's jobs stay out;
- `tools/`, the licences and sources of the executables (`../executables.json`), BusyBox's applet list, and under `licenses/npm/` the licence of every npm package in the Codex adapter.

```sh
bun run bundle -- --executables-out ../.build/out --out dist/bundle.zip
```

`--executables-out` is the output of `../scripts/build-all.sh` (or the `android-runtime-*` artifacts of the Android runtime workflow, which runs this script and keeps the zip as a short-lived artifact). Every entry in the zip is mode 0644: the JavaScript runs through the bundled `node` and the executables ship as native libraries, so nothing in it needs the executable bit. Each patch fails the build when the code it patches has moved, so a desktop change cannot silently drop one.

To package it, build the app with `-PnuphosRuntimeExecutables=true` and `NUPHOS_PHONE_BUNDLE` set to the zip; it lands in the APK's assets as `phone/bundle.zip`. The app unpacks it and starts `phone.cjs` with the bundled `node` (`PhoneRuntimeBundle` in `apps/android/app/src/main/java/ai/nuphos/android/phone`), only in a debug build made with that flag.

## Where this code comes from

The phone runtime was first developed outside this repository, and only part of that source survived. This directory recreates it:

- Most of `phone.ts` (proxies, the code-mode host, process cleanup, the tunnel) is the surviving source.
- The crash log is **re-derived**: it was rewritten as TypeScript from the shipped `phone.cjs` bundle, which has no source map.

Built from this code against the desktop sources that bundle used, the result matches it module by module. The only differences are comments, import names, and these intentional ones:

- The Codex gateway uses the bundle's `rt/` directory as its root, like the desktop's gateways, so the runtime's sign-in sheet finds `codex-login.mjs`.
- The app's own Codex sign-in commands (`login`, `key`, `cancel` and `logout`) are removed. Codex is signed in through the runtime's sign-in sheet, the same one a desktop uses.
- Codex's sign-in state is checked again when `auth.json` appears or disappears, so a sign-in from the sign-in sheet shows up without a restart.
- The other agent CLIs (a gateway for each one, the glibc and musl loaders, their status and an open CONNECT proxy for them) and the extra tools (jq, ssh, openssl) are left out, because no build ships those programs yet. They come back with the change that ships them.
- The runtime reports `unreachable` when registration fails, takes the client header from the start message, and caps the crash log.
- The no-op `error` listeners that keep a lost network from ending the runtime are added where `phone.ts` opens each WebSocket, not inside the shared tunnel client.

## Android 本机 DSH

可选的 DSH 构建在基础 Codex 运行包上增加 DeepSeek Harness。两个运行环境各用独立的 OpenAB 进程、端口、密钥和账号目录，共用 Nuphos 的设备连接。只启用 Codex 的构建仍使用原来的打包命令。

以下命令从 `apps/android` 运行。先准备好基础 `NUPHOS_PHONE_BUNDLE` 和 `NUPHOS_RUNTIME_LOCAL_DIR`。本次验证使用 DSH-Android 的 `f38c8bc`，引擎版本 `0.2.2-rc.5`。按其原生构建说明准备 arm64-v8a 的 Node 和 flock 库，Gradle 按 `runtime/dsh-executables.json` 验证三个文件。无需在手机另装 DSH-Android。

```sh
export DSH_ANDROID_DIR=/path/to/DSH-Android
export NUPHOS_DSH_NATIVE_DIR="$DSH_ANDROID_DIR/toolchains/out/jniLibs/arm64-v8a"
base="$NUPHOS_PHONE_BUNDLE"
out="$PWD/build/phone-dsh"
mkdir -p "$out"
WORK_DIR="$out/work" OUT_DIR="$out/engine" bash "$DSH_ANDROID_DIR/js/build-engine.sh"
(
  cd runtime/phone
  bun install --frozen-lockfile
  node --test --experimental-strip-types test/*.test.ts
  node dsh-bundle.mjs "$base" "$out/engine/engine.zip" "$out/bundle.zip"
)
export NUPHOS_PHONE_BUNDLE="$out/bundle.zip"
./gradlew -PnuphosRuntimeExecutables=true :app:assembleDebug :app:lintDebug
```

在「计算机与运行时」启用「使用这台手机」，找到手机名称下的 DeepSeek Harness。可选 DeepSeek 账号、DeepSeek API key 或 ZenMux API key。选择 ZenMux 时，在手机上输入密钥，在模型选择页勾选所需的模型，或手动输入以英文逗号分隔的模型 ID。首项为默认模型。使用 https://zenmux.dev/api/v1 的 Chat Completions 接口，当前模型设置为文本输入、65536 上下文和 8192 输出上限。模型和额度以供应商账号为准。密钥由 DSH 的凭据服务保存，不写入模型列表。登录成功仅表示本机已保存凭据，需发送实际任务验证提供商的响应。

### 从 ZenMux 获取模型

本机 DeepSeek Harness 下的「ZenMux 模型」直连 `https://zenmux.dev/api/v1/models`，不发送 API Key 或 Manager Key。页面会列出可进行文本对话的模型，支持刷新、按厂商、名称或 ID 搜索，最多选 32 项。目录为公共目录，实际权限和计费取决于账号套餐。

目录中没有的模型，可用「自定义 ID」添加，例如 `vendor/model:route`。支持用英文逗号分隔多个 ID，保留大小写并去重。自定义项与目录项共用 32 个名额，刷新不会删除自定义项。请使用供应商实际支持的 ID。

首次登录前可先保存选择。输入 ZenMux API Key 后，模型 ID 会自动填入，可重新勾选或手改。已配置 ZenMux 时，在列表中保存会修改该账号本机 DSH 的模型配置，供新会话使用。返回键退出不保存。

### ZenMux 订阅用量（可选）

进入「计算机与运行时」，在本机 DeepSeek Harness 下或其登录页面点「ZenMux 管理密钥（选填）」。填写 ZenMux 控制台生成的 Management API Key，点「保存」。模型 API Key 和管理密钥分开使用。跳过这一步不影响 DSH 登录和推理。

手机直连 `https://zenmux.dev/api/v1/management/subscription/detail`，验证成功后才加密保存管理密钥。密钥按 Nuphos 服务器和用户隔离，不经过 Nuphos 后端、DSH 登录流程或模型请求。查看运行环境时自动查询一次，也可以点「刷新」。点「ZenMux 用量 · 管理密钥」可更换或从本机移除密钥。

用量为该管理密钥所属 ZenMux 账号的订阅总量。5 小时和 7 天两个窗口分别展示使用比例、已用与剩余 Flows 及本地时区的重置时间。未开始的窗口没有重置时间。字段定义见 [ZenMux 订阅详情接口](https://zenmux.ai/docs/api/platform/subscription-detail)。
