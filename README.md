# 遇见 · 浏览器远控

浏览器控制端 + Android 被控端。WebRTC 媒体与数据通道，Cloudflare Workers/Durable Objects 信令和 TURN 兜底。

## 当前测试版：0.7.1-dev / versionCode18

- Android仅提供本机访问、权限设置、配对码/二维码、可信待命和停止访问，控制设备只需浏览器。
- 首次必须在被控端允许并选择信任，双端媒体/操作就绪后才生成绑定。新增持久回执、双端ACK及恢复补发；短暂无帧不会丢掉已完成首次就绪的合法回执。
- Android重绑定切换待命身份；新旧信令/媒体通道回调隔离。
- 旋转、息屏亮屏、采集重建及重连会失效旧帧和触控手势；等匹配宽高比的新帧与租约后恢复普通操作。
- 采集异常明确结束本次会话；stop/join及资源释放移到串行后台线程，重建超时不复用未终止资源。
- 自动直连+TURN兜底保持不变，保留强制中继，不新增仅直连档。

## 使用与边界

1. 被控端首次配置官方Shizuku、操作权限和通知；首次及重启后需重新启动Shizuku。不承诺任意Android零配置无人值守。
2. 浏览器打开 https://remote.wanwan.ccwu.cc/control ，输入被控端8位配对码。第一次被控端允许并勾选信任，实际连接成功后保存设备。
3. 以后从设备卡片连接；设备设置可主动配置4–16位数字PIN并选择连接后解锁。每次主动操作最多提交一次，恢复/刷新不重放。
4. 密码及凭证由当前浏览器不可导出CryptoKey和AES-GCM加密保存。服务器不存PIN，不在URL或日志传输PIN。这不能防同源恶意脚本、恶意扩展或他人使用已解锁浏览器。清网站数据会丢本地配置。
5. 单会话30分钟，恢复90秒；可见前台待命及停止入口，受系统保护的密码页面可能黑屏。不绕过系统安全验证，不开放公网ADB或任意远程shell。
6. 旧无效设备卡不能只凭同名判断；请单卡移除，不清全部数据。APK签名不同不要卸载绕过，以免丢绑定。

## 本轮验证

本地Android assembleDebug/lintDebug、Workers typecheck通过，仍有依赖与过时API警告。13项Workers回归及9组Node网页逻辑适配器验证通过，包括绑定ACK补发、旧回调隔离、正确新帧门禁、PIN防重放和断开重连。不是DOM/IndexedDB/WebRTC真机验收；未完成新版真机锁屏、待命身份切换、MediaCodec故障、画质与跨网回归。网页/后端已单独部署0.7.1。

采集仍是scrcpy H264→App本地解码→WebRTC再编码，未重构原生已编码帧桥。未实现浏览器实时down/move/up手势，仍抬起后发送整段。RTT/缓冲/解码统计不是端到端画面延迟，不声称实测降幅。

## 构建与测试

Android：JDK17、Gradle Wrapper8.11.1、compile/target36、build-tools35.0.0。在android目录配置本机SDK后执行 ./gradlew assembleDebug lintDebug。

后端：在server目录安装项目依赖；npm run typecheck、npm test -- --run、npm run test:browser-logic。使用既有cloudflare.config.ts和cf，不新增Wrangler配置。私有配置和TURN密钥不入库。

## GitHub Actions与最新测试版

每次push自动构建APK并保留Actions Artifacts；成功后更新固定 latest-test 预发布Release，附APK、SHA256和构建信息。先上传新资产后清理旧自动资产，失败保留此前包。Release不是正式稳定版。源码push不会自动部署Cloudflare。

默认CI临时debug签名可能无法覆盖另一CI或本机安装。管理员可自行配置YUJIAN_DEBUG_KEYSTORE_B64仓库Secret以稳定debug签名；本任务不上传本机签名私钥、不卸载或清数据。

## 第三方

固定官方scrcpy3.3.4组件与Apache-2.0许可保存在android/app/src/main/assets。Shizuku、WebRTC、OkHttp及ZXing按其各自许可使用。没有复制RustDesk的AGPL源码。
