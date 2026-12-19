# 轻点助手 · SelfClick

一个纯本地的 Android 自动点击器：靠无障碍服务注入手势，把「点哪里、点几下、隔多久」写成方案，用悬浮面板一键跑起来。适合签到、刷课、重复填表、游戏挂机这类手点太累的场景。

**不联网、无广告、无统计、无账号**，所有方案和参数都存在手机本地。

## 直接下载

| 版本 | 定位 | 大小 | 下载 |
| --- | --- | ---: | --- |
| **v2.31** | 内置离线 OCR 的功能修复正式版 | 43.06 MiB | [APK](https://github.com/gejiejie/selfclick-clicker/releases/download/v2.31/SelfClick-v2.31.apk) · [源码](https://github.com/gejiejie/selfclick-clicker/releases/download/v2.31/SelfClick-v2.31-source-clean.zip) · [说明](https://github.com/gejiejie/selfclick-clicker/releases/tag/v2.31) |
| **v2.26** | 无内置 OCR 模型的轻量功能冻结版 | 1.21 MiB | [APK](https://github.com/gejiejie/selfclick-clicker/releases/download/v2.26/SelfClick-v2.26.apk) · [源码](https://github.com/gejiejie/selfclick-clicker/releases/download/v2.26/SelfClick-v2.26-source-clean.zip) · [说明](https://github.com/gejiejie/selfclick-clicker/releases/tag/v2.26) |
| v2.32–v2.34 | vivo / OriginOS 无障碍兼容性实验版（预发布，未稳定解决） | 约 43 MiB | [Release 与说明](https://github.com/gejiejie/selfclick-clicker/releases/tag/v2.32-vivo-experiments) |
| v1.0–v2.32 | 本地历史安装包归档，共 30 个 APK | — | [归档 Release](https://github.com/gejiejie/selfclick-clicker/releases/tag/archive-v1.0-v2.32) |

完整修改记录见 [CHANGELOG.md](https://github.com/gejiejie/selfclick-clicker/blob/master/CHANGELOG.md) 或各 Release 页面；每个正式 APK 均附 `.sha256` 校验文件。

> **体积说明**：v2.27 起 APK 从约 1.2 MB 增至约 43 MB，主要原因是 ML Kit 文字识别原生库为 `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64` 四个 ABI 各打包一份；OCR 模型 assets 约 2.38 MiB。后续可用 ABI splits / App Bundle / `abiFilters` 出真机专用包，arm64-only 预计约 15 MiB，但裁剪后需要回归 OCR、找图和手势执行。
>
> **vivo 限制说明**：v2.32–v2.34 尝试了 `isAccessibilityTool`、移除截屏能力声明、更换 `applicationId` 等方向，在部分 vivo / OriginOS 5 机型上仍可能被系统安全策略关闭。无 root、无系统签名、非 Device Owner 的普通侧载方案不能保证长期可用；详见实验版 Release 说明。

APK 使用同一 Android debug 证书签名，可以直接侧载安装；同签名版本可覆盖升级，数据保留。更换包名的 v2.34 实验包不能与正式包直接覆盖升级。

## 能做什么

- **九种动作**：点击 / 双击 / 长按 / 连点 / 滑动 / 找图点击 / 找控件点击 / 找色点击 / 文字输入 / 等待
- **录制回放**：悬浮条上点「● 录制」，手点一遍就自动生成动作序列，动作之间的真实停顿时间一并记录（可一边录一边真点）；最后一步到按 ✓ 结束录制的空档**不会**被算成等待
- **找图 / 找色 / 找控件**：点「点图」后在截图上点一下或拖一块（没控件的游戏画面会自动框一块默认大小，可拖四角微调），按 NCC 归一化互相关匹配；或按 ARGB 容差找色，或按文字/控件描述定位。找到才点，找不到可按设置停脚本。找图可以限定「只在这条的点周围 ±N% 屏宽内找」，屏幕大时明显更快；同屏多处都像时默认点离锚点最近的那一处
- **悬浮控制**：可拖拽悬浮球（单击开始/停止、长按开面板）、悬浮面板（开始/暂停/停止、切方案、逐条试跑）
- **屏幕编号点**：把每条动作画成带序号的小圆，运行时当前那条变绿放大；圆点可以直接拖动改坐标、点开就地改等待时间
- **绑定应用**：只在你指定的应用在前台时执行，切走自动暂停、切回继续；分屏时两个 App 各占一半也算；个别系统只认焦点窗口时可能仍按单个处理；分身/双开不在应用列表里时可以「手动填包名」
- **限制条件**：定时窗口（可跨零点）、屏幕文字出现/不包含才执行
- **多方案 + 组合执行**：每方案独立动作列表、循环次数、默认间隔；方案页可长按拖动排序、搜索、多选批量启用/停用/删除/合并成一个新方案，也能单独导出/导入某个方案
- **顺序执行**：打开「按顺序跑所有启用方案」后，**由悬浮球启动**（点一下按列表顺序依次跑，再点停止），助手界面里不再放开始按钮，避免误启动
- **防检测**：点坐标随机抖动半径、0~3 档随机化强度
- **备份迁移**：导出/导入 JSON（全量方案 + 动作 + 参数）
- **诊断日志**：闪退后到「设置 → 诊断日志」直接导出 txt，不用连电脑；只记崩溃栈和启动/开始/停止几个节点，不记坐标和输入的文字

坐标一律按 0~1 百分比保存，换分辨率或换机型不用重录。

## 安装与首次使用

1. 下载上面的 APK 安装（首次需允许「安装未知来源应用」）。
2. 打开应用，按首页提示开启两项权限：
   - **悬浮窗**：`设置 → 应用 → 轻点助手 → 显示在其他应用上层`
   - **无障碍**：点应用里的「去开启无障碍」，会在系统列表里定位到「轻点助手」那一行，打开即可
3. 回到应用 →「＋点击」或用「屏幕取点」录第一个点 → 点「开始」。
4. 想批量录制就点「● 录制」，录完点 ✓，脚本会自动填好动作列表。

> 部分国产 ROM（MIUI / HyperOS、OriginOS、ColorOS 等）会杀后台，建议在系统设置里给本应用「允许后台运行 / 自启动」，否则熄屏久了服务可能被回收。

## 从源码构建

环境：JDK 17、Android SDK（platform 34 + build-tools 34）、Gradle 8.7。

```bash
git clone https://github.com/gejiejie/selfclick-clicker.git
cd selfclick-clicker
echo "sdk.dir=/path/to/Android/sdk" > local.properties
./gradlew assembleRelease     # 产物：app/build/outputs/apk/release/app-release.apk
```

- release 走 `signingConfig = debug` + R8 + 资源裁剪；v2.26 轻量包约 1.2 MB，v2.27 起因内置 OCR 原生库约 43 MB。要正式分发请换成自己的 keystore（换签名需要先卸载旧版）。
- `gradle-wrapper.properties` 里的分发地址指向腾讯云镜像，国内网络更稳；能直连 `services.gradle.org` 的话改回去也行。
- 依赖仓库配了阿里云镜像 + google() + mavenCentral()，见 `settings.gradle.kts`。

## 项目结构

```
app/src/main/java/com/selfclick/auto/
  Models.kt         数据模型（动作 / 方案 / 配置）与 JSON 序列化
  Store.kt          SharedPreferences 读写
  ClickService.kt   无障碍服务：dispatchGesture 注入、截屏、读屏文字、输入文字
  Engine.kt         执行引擎：循环 / 组合 / 定时 / 条件 / 绑定门禁
  OverlayService.kt 悬浮球与悬浮面板
  RecorderOverlay.kt 录制浮层与手势采集
  MarkerLayer.kt    屏幕编号标记层（含可拖拽把手）
  PointCard.kt      点位上就地改参数的小卡片
  TemplatePicker.kt 截图框选（模板）/ 取色
  AutoFind.kt       模板存储与 NCC 匹配、找色
  FindFlows.kt      取样 / 取色流程
  AppPicker.kt      应用列表与「自动识别」绑定
  EditorSheet.kt    动作编辑面板
  ProfileSettings.kt 设置页（全局参数、模板库、备份迁移）
  MainActivity.kt   主界面（Compose）
  ui/Ui.kt          主题、通用组件与工具函数
```

关键约定：坐标存 0~1 百分比；`Action.delay = -1` 表示跟随方案默认间隔，其余值是「执行这一步之前等多久」；多候选文字用 `|||` 分隔。

## 隐私

- 应用没有 `INTERNET` 权限，物理上无法联网，也不会采集任何数据。
- 配置、方案、截图模板全部存在应用私有目录，卸载即清空。
- 无障碍权限只用于：注入点击/滑动手势、截屏（找图找色取样）、读取当前屏幕文字（条件触发）。
- `QUERY_ALL_PACKAGES` 仅用于「绑定应用」时列出手机上可启动的应用。

## 已知限制

- debug 签名，不适合上架应用商店；部分安全软件可能提示风险（无障碍类应用普遍如此）。
- 找图依赖截图模板，分辨率/DPI 差异大或界面换主题时匹配率会下降，建议在同一台设备上取样。
- 截图节流约 480ms，找图轮询别设太密。
- 无障碍服务在应用被强停、重启后可能被系统关闭，需要重新开启。
- 部分 vivo / OriginOS 机型的安全中心可能以“风险应用监控”为由强制关闭无障碍；v2.32–v2.34 的实验性适配未形成稳定绕过方案，请以自己设备的实际系统策略为准。

## 版权与使用范围

- **APK 可自由下载、安装，也可以直接转给朋友用。**
- 源码仅供浏览与学习，未经许可请勿重新打包分发或改名发布。
- 请只在自己的设备、自己的账号上使用。用在第三方应用时注意对方用户协议，涉及支付、抢购、刷量、破解等用途请自行评估风险，作者不承担责任。
- 本仓库未附带开源许可证；如希望别人能自由修改再发布，可自行补充 MIT 或 Apache-2.0。
