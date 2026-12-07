# 遇见 · Yujian Remote

浏览器控制端 + Android 被控端的远程控制开发项目。WebRTC 视频和受授权 DataChannel 操作，Cloudflare Workers / Durable Objects 信令与 TURN 兜底，免 Root。

当前：**0.7.0-dev / Android versionCode 17 / Shizuku桥8**，待验证开发版，不是稳定发布版。

## 0.7.0 变更

- Android 仅作被控端：界面为“本机访问 / 设置”；移除原生控制设备列表、扫码控制、密码发送、控制端前台服务和扫码相机依赖。保留本机采集、授权、待命、配对码分享及二维码生成。
- 首次配对不能只收到授权就创建持久设备：手机采集/数据通道就绪、浏览器收到实际帧和有效操作租约后，双方发送 pairing-ready，云端才签发可信设备；拒绝、权限未完成、媒体失败不提前生成设备卡片。
- 已有有效 host 绑定与浏览器加密密码配置保留。不按设备名自动删除旧失败卡片：旧版记录无法仅凭同名安全识别；在那张无效卡片设置中“移除本地设备”即可，不要清空整个网站数据。
- 浏览器默认允许直连和中继，保留“强制中继”诊断选项。已有安卓强制中继设置保留；若要测试直连，关闭被控端高级连接设置中的强制中继。ICE all 不保证一定直连，选路结果以统计为准。
- 采集画质联动：省流最长边720/20fps/0.9Mbps，均衡960/30fps/1.6Mbps，高清1600/30fps/4Mbps；WebRTC 编码档位同步，切换时短暂重启采集并更新几何租约。
- 本地 H264 解码仅在支持时开启低延迟模式；积压的已解码输出帧丢弃，仅渲染最新可用帧，不随意丢 H264 依赖帧。
- Shizuku 常驻输入注入代替每次点击/滑动/唤醒启动 input 进程。手势仍在浏览器抬起后发整段，不宣称已实现实时触摸 down/move/up 传输。
- 浏览器显示选路、RTT、接收播放缓冲和浏览器解码平均耗时。这些不是端到端画面延迟，也不含全部手机双重编解码耗时。

采集链仍是 scrcpy H264 → 本地解码纹理 → WebRTC 再编码 → 浏览器解码。原生已编码帧桥接没有实施，不以参数优化冒充彻底消除双编解码。

## 验证边界

本地 Android assembleDebug/lintDebug、Workers typecheck、12项Workers回归与网页原逻辑Node I/O适配测试通过；仍有非阻断编译警告。新增测试覆盖未双端ready不签绑定、单端ready后结束不签绑定、网页拒绝提前bound消息、有效绑定不重复卡片。

未完成新版本真机首次权限拒绝/成功绑定、一键锁屏、注入兼容、画质切换和延迟前后对比。Node适配不等于实际DOM/IndexedDB；云端编译成功不等于产品验收。不得用打包成功宣称延迟降低到具体数值。

新首次绑定需0.7.0被控APK配合新网页；旧APK不会发送pairing-ready，不能建立新持久绑定。已有可信设备仍可连接。不要卸载/清数据作为升级策略。

## 自动打包与最新测试版

每次 push（不限分支，无路径过滤）或手动运行 Build Android APK：

1. Ubuntu24.04 + Java17 + Gradle Wrapper8.11.1，显式定位SDK工具，Android36/build-tools35.0.0。
2. assembleDebug 与 lintDebug，上传 APK、SHA256SUMS 和 commit 信息到本次 Actions Artifacts（14天），lint报告7天。
3. 成功后更新固定 latest-test 预发布 Release **最新测试版**，附APK、校验和与构建信息。

发布串行化、旧构建不能回退新发布；新附件成功上传后只清理旧自动生成附件，保留用户文件。失败不替换上次成功包。构建job只读，独立publish使用仓库内置GITHUB_TOKEN contents:write，无需PAT。不配置Cloudflare自动部署。

**签名**：未配置固定签名时，临时runner debug密钥可能与旧CI或本机包不同，不能保证覆盖安装。管理员可自行设置YUJIAN_DEBUG_KEYSTORE_B64 Secret（标准Android debug.keystore Base64）；本任务不上传签名私钥。不要因签名不匹配而卸载清除绑定。正式release签名另行管理，版本code正常递增。

## 使用

安卓被控端首次安装需由设备所有者配置官方Shizuku、操作授权、通知并检测画面；重启后按官方方式重新激活。首次浏览器配对明确勾选信任，实际连接成功后才保存设备。可见前台待命及停止入口保留。

密码由控制浏览器设备设置主动配置，本地AES-GCM加密；服务器不存PIN。受授权DataChannel走正常系统验证，结果未知只查询，不自动重放；保护窗口可能黑屏。不开放公网ADB、不执行任意远程shell、不关闭安全锁/SELinux。

## 本地构建

Android 安装Java17与SDK，配置本机 android/local.properties，在android目录执行：

```sh
chmod +x gradlew
./gradlew assembleDebug lintDebug
```

server目录：

```sh
npm ci
npm run typecheck
npm test -- --run
npm run test:browser-logic
```

自行部署使用自己的Cloudflare账号、域名及TURN secrets，保留本工程cf配置。测试服务无公共SLA。

## 第三方与隐私

内置官方scrcpy3.3.4 server和Apache2许可，见assets/scrcpy-LICENSE.txt；其他依赖见构建文件。仅参考RustDesk生命周期设计原则，未复制AGPL代码。

源码不含SDK本机路径、OAuth、TURN长期密钥、真实PIN、私有绑定凭证、设备截图日志或签名私钥。浏览器本地加密不能防同源XSS、恶意扩展或他人使用已解锁浏览器。
