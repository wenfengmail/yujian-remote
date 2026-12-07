# 遇见 · Yujian Remote

浏览器控制端 + Android 被控端的远程控制开发项目。使用 WebRTC 视频和 DataChannel 操作，Cloudflare Workers / Durable Objects 信令及 TURN 中继，免 Root。

当前 Android：0.6.1-dev，versionCode 16，Java 17，minSdk 26，compile/targetSdk 36。这是待验证开发版，不是稳定发布版。

## 目录

- `android/`：原生 Java View、Shizuku Binder 采集桥、固定官方 scrcpy 3.3.4 server 和许可。
- `server/src/controller.html`：原生单文件浏览器控制端。
- `server/src/index.ts`：Cloudflare 信令、可信绑定和会话生命周期。
- `server/test/`：Workers 回归与网页原逻辑 I/O 适配测试。
- `.github/workflows/build-apk.yml`：每次 push 自动构建 APK 并更新测试版 Release。

## APK 自动构建与下载

每次 push（不限分支，无路径过滤），或 Actions 中手动运行 **Build Android APK**：

1. Ubuntu 24.04、Temurin Java 17、固定 Gradle Wrapper 8.11.1。
2. 安装 Android 36 / build-tools 35.0.0，执行 `assembleDebug lintDebug`。
3. 成功后在本次运行的 Artifacts 下载 `yujian-apk-运行编号`，包含 APK、SHA256SUMS.txt 和 commit 信息，保存 14 天。
4. Lint 报告另存 7 天。没有自动部署 Cloudflare，也不读取 TURN 密钥。
5. 独立发布 job 更新固定 `latest-test` 标签的 **最新测试版** 预发布 Release，附上 APK、校验和及构建信息；下载入口始终是仓库 Releases 中的同一条测试版。

发布只在成功构建之后进行。发布 job 使用仓库内置 GITHUB_TOKEN 的 contents:write，无需新增 PAT；构建 job 仍是只读。发布串行、按构建编号防旧任务覆盖新版本。先上传新附件，成功后才清理旧的自动生成附件；用户自行上传的其他文件不清理。上传失败保留此前发布的测试包。保留 `latest-test` 给自动发布，不手工推送该标签。

这是可变的开发测试版本，不作为正式 Release，也没有配置正式版本标签发布。`latest-test` 标签随成功构建移动到对应提交，因此该标签的源码包也随之更新。若仓库启用不可变 Release 或标签保护导致更新失败，流程会报错，不绕过权限设置。

Workflow 已配置不等于某次远端构建已成功；以 Actions 运行结果为准。参考 [GitHub Gradle CI 文档](https://docs.github.com/en/actions/tutorials/build-and-test-code/java-with-gradle)。

### 调试签名注意

默认临时 runner 生成 debug 密钥，可能与本机或其他构建的签名不同，不能保证覆盖安装。不要为绕过签名错误而卸载应用，卸载会丢可信绑定和数据。

需要固定 CI 调试签名时，由管理员自行设置仓库 Secret `YUJIAN_DEBUG_KEYSTORE_B64`（标准 Android debug.keystore 的 Base64，默认 debug 别名和密码）。密钥仅在 runner 私有目录临时恢复，任务退出清理，不能提交到仓库。本次未上传本机签名私钥或设置 Secret。生产 release 签名另行管理。

versionCode 保持 16；后续发布新版本时正常递增。

## 本地构建

Android：安装 Java 17 和 Android SDK，配置本机 `android/local.properties`，然后：

```sh
cd android
chmod +x gradlew
./gradlew assembleDebug lintDebug
```

后端：

```sh
cd server
npm ci
npm run typecheck
npm test -- --run
npm run test:browser-logic
```

自行部署时使用自己的 Cloudflare 账号、域名和 TURN secrets；保留本工程 `cf` 配置，不另行添加 Wrangler 配置。默认测试服务地址见构建配置，不代表公共服务 SLA。

## 首次使用与权限

被控端必须由设备所有者首次配置官方 Shizuku 并授权；重启后需按官方方式重新激活。应用使用可见前台待命和停止入口。首次配对由被控端确认，主动信任后才可后续一键接入。

不开放公网 ADB、不执行任意远程 shell、不关闭 SELinux 或系统安全锁。锁屏 PIN 通过受授权数据通道走正常系统验证，受保护窗口可黑屏。

浏览器设备配置可主动添加数字 PIN，当前浏览器本地 AES-GCM 加密，服务器不存 PIN。刷新、后台恢复和自动重连不重放密码；未知结果只查询。不承诺防同源 XSS、恶意扩展或他人使用已解锁浏览器。

## 0.6.1 修复与验证边界

- 被控端配对页倒计时、手动刷新及符合条件的前台到期刷新。
- 独立息屏状态，控制端遮住旧帧；主动唤醒后等待新帧。
- 显式断开清理和旧异步回调隔离，避免阻塞下次连接。

本地 Android 编译/lint、Workers 回归和 Node 原网页逻辑适配检查曾通过，仍有非阻断警告。适配检查不是实际 DOM、IndexedDB 或安卓锁屏验收。新版配对刷、真实电源键息屏、断开后一键新视频和输入尚未完成真机复测。

可信网页配对/一键、真实 PIN 配置与解锁、长后台、自然 Doze、跨独立运营商网络、刷新后操作通道仍需继续验收，不能用打包成功代替产品验证。

## 第三方组件与隐私

内置官方 scrcpy 3.3.4 server，许可证见 `android/app/src/main/assets/scrcpy-LICENSE.txt`。其他依赖按构建文件从官方源获取并遵守各自许可。仅参考 RustDesk 生命周期设计原则，没有复制其 AGPL 源码。

仓库不包含本机 SDK 配置、OAuth、TURN 长期密钥、真实设备密码、私有绑定/会话票据、用户截图/设备日志或签名私钥。
