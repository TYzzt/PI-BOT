# PiBot 安卓本机看屏与操作评估

2026-12-16 · 评估基线 PiBot `edb82e0` · [Freefall v0.7.0](https://github.com/colonelpanic8/freefall/tree/8a666efcc3a1844f5a2edfe9b27e40c6671b64e3/android)

## 实际集成

使用方法见 [Android 说明](../android/README.md)。以下原始评估用于追溯设计取舍。实现沿用 PiBot 的语音和视觉模型，没有引入 Freefall 源码、私有协议或第三方账号授权。

- 通话 WebSocket 的二进制帧仍为音频。看屏使用单独的 JSON 消息。仅安卓连接注册 `phone_screen`，授权时生成共享 ID，每次由服务端分配唯一请求 ID，并在断线、打断和结束时作废未完成请求。图像不会写入消息附件或生成追踪。
- 截图最长边 1280 像素，JPEG 上限 520000 字节。视觉请求使用当前 Bot 模型的 Responses 接口，设置 `store: false`。服务商侧留存取决于其政策。跟随模式只在本地采样发现画面变化时触发，按需更新标注。
- 协助操作使用 Android 无障碍控件动作，无需 Shizuku。仅在授权会话内读取当前窗口，用户确认时重新核对应用、窗口、控件位置与文字，拒绝密码框和已知敏感标签。启发式检查无法判断所有控件的实际后果，必须保留人工确认。
- 模拟器验证了授权、真实画面采集、标注、画面跟随、确认后打开应用和锁屏停止。回声测试使用合成音频。仍需在不同机型上评估扬声器回声、持续耗电及延迟。

## 初始评估

**建议先做“通话中看当前应用，告诉我点哪里”。** 用户在这台手机上主动开始共享，问“下一步点哪里”，PiBot 取一帧，语音回答并短暂圈出目标。第一版没有输入权限。满足这个场景后再试验代点。若目标是持续跟随画面和即时打断，需要另测连续视频方案，单帧问答不能证明这项能力。

## 两条接入路线

| 选择 | 可获得的能力 | 代价与判断 |
| --- | --- | --- |
| PiBot 通话 + 按需视觉分析 | 保留现有 Bot、语音、模型配置和账号体系。无需额外登录 ChatGPT，前提是配置可用的视觉模型 | 需要开发图像传输、视觉推理及标注返回。建议作为主线 |
| 独立 Skydive 实验模块 | 可验证持续传屏、语音指令、标注和操作体验 | 依赖有权限的 ChatGPT 账号和非公开协议。不能把 PiBot API Key 填进现有登录流程。单独开关、单独授权，与 PiBot 通话互斥，暂不随主包发布 |

## 源码核查

Freefall 路径相对 `android/app/src/main/java/io/github/colonelpanic8/freefall/`。

| 位置 | 观察与影响 |
| --- | --- |
| `auth/ChatGptLogin.kt`、`skydive/SkydiveSignaling.kt` | 设备码授权和令牌刷新，向 `chatgpt.com/realtime/sd` 发起信令。客户端没有通用模型接入层。不要把令牌交给 PiBot 服务端 |
| `skydive/AndroidSkydiveSession.kt`、`control/ShizukuControlUserService.kt` | Shizuku 经反射创建 UiAutomation，Portal 走本机 HTTP。循环目标间隔分别为 100 和 400 毫秒，实际还受截图和编码耗时影响。锁屏会停止，画面尺寸变化要求重开会话。仅看屏也依赖控制后端 |
| `skydive/SkydiveAgent.kt` 的 batch、perform | 会话内按 command_id 去重，指针操作后等待新帧，有时间戳时过滤旧画面。已派发动作可能在停止后完成。缺时间戳时，已发送新帧不能证明模型看过该帧。保持屏幕尺寸切应用也可能使坐标失效 |
| `skydive/SkydiveCommands.kt`、`skydive/SkydivePrompts.kt` | 收到 computer.confirm 会终止，未实现确认后继续。提示词明确助手没有语音输出，不能直接替代 PiBot 双向通话 |
| `FreefallHudOverlay.kt`、`SkydiveInkOverlay.kt` | 可借鉴可拖动控制条和触摸穿透标注分层。需实测遮挡、悬浮窗被禁、标注进入下一帧造成反馈等问题 |

Freefall 为 MIT 许可。若复制或改写其代码，应随附原版权与许可文本，记录来源版本，另核对引入的依赖。PiBot 当前 compileSdk 37、minSdk 26，Freefall 用 37.1、minSdk 24。上游构建脚本特别说明 WebRTC 在开启 R8 压缩时出现 JNI 加载崩溃，需独立验证发布包。

## PiBot 的改动边界

1. [虚拟手机](virtual-phone.md) 由执行电脑连接指定 ADB 设备。[PhoneControlScreen](../android/app/src/main/java/dev/pibot/android/ui/PhoneControlScreen.kt) 在后台释放人工接管。本机助手需要用户切到目标应用后继续工作。两者分开入口、设备标识和授权，禁止自动回退到另一台设备。
2. [VoiceCallService](../android/app/src/main/java/dev/pibot/android/voice/VoiceCallService.kt) 已管理录音、播放、静音和打断。保留唯一录音源。[语音服务](../server/src/voice.ts#L388) 把客户端二进制帧当音频，[桌面观察工具](../server/src/voice.ts#L674) 又会移除 image。直接发送 JPEG 会被当成音频，照搬桌面工具也无法让模型看到像素。
3. 安卓新增独立的屏幕共享前台服务和系统授权入口。按 [MediaProjection 文档](https://developer.android.com/media/grow/media-projection) 处理每次授权、系统停止回调和尺寸变化。优先单应用共享。首版可只显示语音提示，悬浮权限单独申请。单应用画面在全屏上的偏移无法确定时禁画坐标。
4. 语音连接只传控制事件。建议新增独立鉴权的单帧上传接口，绑定当前用户、Bot、通话、手机和一次性请求 ID。仅在用户主动提问且共享有效时取帧。限制大小、频率和并发，超时丢弃，禁止写入聊天附件、日志和长期存储。明确告知用户图像会交给哪家模型服务。视觉模型返回短说明和归一化目标框，语音模型读说明，手机校验帧号、尺寸和画面变化后再绘制。
5. 后续代点模块默认关闭。单独授权 Shizuku，仅开放有限手势，拒绝任意命令。动作绑定会话、目标应用、帧号、有效期和唯一 ID。执行前重新核对目标，无法确认时暂停。屏幕文字一律视作数据。支付、发送、删除和凭据输入交由用户手动完成。断线后不重放结果未知的动作。

## 验收门槛

| 场景 | 必须观察到的结果 |
| --- | --- |
| 未授权、拒绝悬浮窗、缺少视觉模型 | 普通通话可用，未授权不传帧，无视觉能力时明确提示 |
| 横竖屏、分屏、键盘弹出、切应用、模型迟到 | 旧标注消失，无可靠映射时只给文字或语音 |
| 系统停止共享、锁屏、结束通话、断网 | 释放采集与悬浮窗，作废在途结果，重连不自动恢复共享 |
| 实机中文界面、长通话、弱网 | 记录取帧到首句回答及标注的中位和 P95 延迟、每问流量、温升与语音打断表现 |
| 代点实验 | 重复 ID、旧帧、手动接管、目标切换、动作回执丢失均不产生第二次点击 |

## 验证范围

已检查本地 Git 历史、代码、构建配置和上游 CI。安卓首个提交为 `338cfbf`，香港时间 2026-12-16。到 v0.7.0，安卓目录在 `3ba97c4` 后仅改版本名。[该提交的安卓检查通过](https://github.com/colonelpanic8/freefall/actions/runs/49708737996/job/153123715664)。[v0.7.0 的检查](https://github.com/colonelpanic8/freefall/actions/runs/49796681962/job/153417867944) 在更新日志及下载页检查阶段失败，后续单测跳过。另一个签名 APK 构建任务成功。

本机 Gradle 9.9.4 下载直连及代理失败，改用 curl 下载超时，已安装的 Android SDK 平台最高为 37.0。未在本机跑完单测、安装 APK、授权账号或验证真机表现。上述时序风险来自代码审查，尚未在真机复现。
