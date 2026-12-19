# 轻点助手 · SelfClick

一个纯本地的 Android 自动点击器：靠无障碍服务注入手势，把「点哪里、点几下、隔多久」写成方案，用悬浮面板一键跑起来。适合签到、刷课、重复填表、游戏挂机这类手点太累的场景。

**不联网、无广告、无统计、无账号**，所有方案和参数都存在手机本地。

## 直接下载

| 版本 | 大小 | 系统要求 |
| --- | --- | --- |
| [轻点助手 v2.26 APK](https://github.com/gejiejie/selfclick-clicker/releases/download/v2.26/SelfClick-v2.26.apk) | 1.2 MB | Android 7.0（API 24）及以上 |
| [轻点助手 v2.25 APK](https://github.com/gejiejie/selfclick-clicker/releases/download/v2.25/SelfClick-v2.25.apk) | 1.2 MB | Android 7.0（API 24）及以上 |
| [轻点助手 v2.24 APK](https://github.com/gejiejie/selfclick-clicker/releases/download/v2.24/SelfClick-v2.24.apk) | 1.2 MB | Android 7.0（API 24）及以上 |
| [轻点助手 v2.23 APK](https://github.com/gejiejie/selfclick-clicker/releases/download/v2.23/SelfClick-v2.23.apk) | 1.2 MB | Android 7.0（API 24）及以上 |

> **v2.26**：1,272,293 字节，SHA256 `bfc01bd9248c4d0eb9aafb2fc0a08b3b07769744b1222ec56691699dab5ef6e9`，修掉「拖动动作后闪退、再进秒退」（分隔条 key 撞车），拖动改成边走边换位；「按顺序跑方案」改由悬浮球启动；方案页加拖动排序、搜索、多选批量、合并、单方案导出导入。**v2.26 的 Release 尚未上传，上面那条直链要等上传后才可下**。
> **v2.25**：1,258,477 字节，SHA256 `8253f259fe683b340662f3fa0d6f87db5277a7820cbf8b05ec1304ee4b3d6563`，新增「设置 → 诊断日志（可导出 txt）」「绑定应用 → 手动填包名（分身/双开）」「动作 ⋮ → 移到最前」，并给动作列表加了拖动到边缘自动滚动。
> **v2.24**：1,248,657 字节，SHA256 `1eaa91e3703f8b9b31c9bee447b5fb894e9f9c15bfe9e6b85cfa829d833b3b7d`，修复「条件命中误判」。
> **v2.23**：1,248,557 字节，SHA256 `a3096ad564e578e4e93dc4c0ac64df7778ae84fa9dd018bdc2b30eeceefb8acb`。
> v2.18~v2.26 各版本改了什么见 Releases 页面对应版本的说明。

所有版本都在 [Releases](https://github.com/gejiejie/selfclick-clicker/releases) 页面。APK 使用 Android debug 证书签名，可以直接侧载安装；同签名的后续版本可直接覆盖升级，数据保留。

## 能做什么

- **九种动作**：点击 / 双击 / 长按 / 连点 / 滑动 / 找图点击 / 找控件点击 / 找色点击 / 文字输入 / 等待
- **录制回放**：悬浮条上点「● 录制」，手点一遍就自动生成动作序列，真实停顿时间一并记录（可一边录一边真点）
- **找图 / 找色 / 找控件**：框选模板后按 NCC 归一化互相关匹配，或按 ARGB 容差找色，或按文字/控件描述定位；找到才点，找不到可按设置停脚本。找图可以限定「只在这条的点周围 ±N% 屏宽内找」，屏幕大时明显更快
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

- release 走 `signingConfig = debug` + R8 + 资源裁剪，成品约 1.2 MB；要正式分发请换成自己的 keystore（换签名需要先卸载旧版）。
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

## 版权与使用范围

- **APK 可自由下载、安装，也可以直接转给朋友用。**
- 源码仅供浏览与学习，未经许可请勿重新打包分发或改名发布。
- 请只在自己的设备、自己的账号上使用。用在第三方应用时注意对方用户协议，涉及支付、抢购、刷量、破解等用途请自行评估风险，作者不承担责任。
- 本仓库未附带开源许可证；如希望别人能自由修改再发布，可自行补充 MIT 或 Apache-2.0。
