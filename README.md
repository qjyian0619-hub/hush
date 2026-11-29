# hush

hush 是一个 KernelSU + LSPosed 模块。它让**你勾选的应用**以为自己在另一个时区，界面语言也随之切换，同时读不到 SIM、运营商、定位和 Wi-Fi 信息。手机本身的语言、时区、通话和网络都不受影响。

当前版本 1.2.1，在 [Releases][releases] 下载 `hush-ksu-<版本>.zip`。

> hush 只改变应用在本机读到的内容，不改变你的出口 IP，也不能保证账号安全。

## 效果

| 在勾选的应用里 | 读到的值 |
| --- | --- |
| 时区 | 所选时区，按时区数据库处理夏令时（Java、ICU、`TZ`、系统属性） |
| 语言 | 跟随时区的语言（`Locale`、`LocaleList`、资源配置、系统属性） |
| SIM / 运营商 | 无卡；国家、MCC/MNC、运营商名、号码、订阅列表、基站信息均为空 |
| 定位 | 定位关闭：没有最近位置，位置请求被接受但不会得到位置 |
| Wi-Fi | SSID 为 `<unknown ssid>`，BSSID 和 MAC 为 `02:00:00:00:00:00`，扫描结果为空 |

开启**浏览器保护**后，Chrome 和 Edge 中的网页还会：

- 使用所选语言（`navigator.language`、`Accept-Language`）和所选时区，冷启动打开的第一个网页也一样（需要 Zygisk）；
- 拒绝网页定位和传感器请求；
- WebRTC 只能经代理发送 UDP（`disable_non_proxied_udp`），不会绕过 VPN 暴露真实地址。

## 时区与语言

语言由时区决定，不单独设置：

| 时区 | 语言 |
| --- | --- |
| 洛杉矶 `America/Los_Angeles`（默认） | 美式英语 `en-US` |
| 纽约 `America/New_York` | 美式英语 `en-US` |
| UTC | 美式英语 `en-US` |
| 东京 `Asia/Tokyo` | 日语 `ja-JP` |
| 台北 `Asia/Taipei` | 繁体中文 `zh-TW` |
| 新加坡 `Asia/Singapore` | 新加坡英语 `en-SG` |
| 伦敦 `Europe/London` | 英式英语 `en-GB` |

## 安装

**需要：** arm64、Android 9 或更新版本、KernelSU，以及支持 libxposed API 102 的 Zygisk 版 LSPosed。想让 Chrome 和 Edge 冷启动后的第一个网页也使用所选时区，还需要已启用的 Zygisk 加载器（Zygisk Next、ReZygisk 或 NeoZygisk）。

1. 下载 [hush-ksu-<版本>.zip][releases] 并复制到手机，在 **KernelSU → 模块** 中安装，然后手动重启。安装器会同时以机主用户（user 0）身份装好后台应用 `dev.local.regionguard`，它没有桌面图标。
2. 在 **LSPosed → 模块** 中启用 **hush**，勾选要保护的应用。要保护网页，也勾选 Chrome 或 Edge。
3. 打开 **KernelSU → 模块 → hush → WebUI**（或点「执行」），选择时区，打开「应用保护」，按需打开「浏览器保护」，然后保存。
4. 强行停止并重新打开勾选的应用和浏览器。

已经通过 USB 调试连接的手机，也可以在电脑上运行 `scripts\install-ksu.ps1`。它调用 KernelSU 的正常安装器，然后立即启用 WebUI 和状态同步，不用重启。Zygisk 部分仍要等下次开机才会加载。这个脚本会核对 `backup/device-id.txt`，只用于事先准备好的那台手机。

## 日常使用

- **更换时区**：在 WebUI 中选好后保存，再强行停止并重新打开受影响的应用和浏览器。已在运行的应用不会自动切换。
- **临时关闭**：在 KernelSU 中关闭 hush 模块，后台随即收到；此后新启动的应用不再受保护，已在运行的应用要重新打开。也可以在 LSPosed 中关闭。
- **只关浏览器**：关闭「浏览器保护」后，Chrome 和 Edge 不再被改写。已经写进浏览器配置的语言、WebRTC 和定位设置会保留，要恢复原值见[停用与还原](#停用与还原)。
- **更新模块**：覆盖安装新 ZIP。如果 Zygisk 部分有改动，需要重启一次。

## 工作原理

```
KernelSU WebUI ──► bridge.sh ──► 后台应用（ContentProvider）──► LSPosed 远程偏好
                       │                                          │
                       ▼                                          ▼
       /data/adb/regionguard/renderer-zone          勾选的应用进程（GuardHook）
                       │                          Java 钩子 + libc 属性钩子
                       ▼
   Zygisk：Chrome / Edge 的应用 zygote → 网页渲染进程
```

**配置。** WebUI 只加载本地文件，通过 `bridge.sh` 调用后台应用的 ContentProvider。后台再通过 libxposed service 把设置写进 LSPosed 的远程偏好，被注入的应用在启动时读取。

**模块开关与开机标识。** 后台是普通应用，看不到 KernelSU，所以 `bridge.sh` 每次调用都附上两项只有 root 才知道的信息：模块开关是否打开，以及内核的开机标识（`/proc/sys/kernel/random/boot_id`）。应用启动时用自己读到的开机标识核对，只认本次开机同步过的状态。在 KernelSU 中关掉模块再重启手机，模块脚本不会运行，标识对不上，保护随之关闭。每次打开 WebUI 都会重新同步；`watch.sh` 用 inotify 监听模块目录里的 `disable` 和 `remove`，开关一变就同步。

**开机。** 后台应用支持在解锁前运行，状态文件放在设备加密存储里，所以系统一启动完成（锁屏出现时）就能同步，不必等解锁。勾选的应用有的在解锁前就会被系统唤醒（推送、开机广播），在同步之前启动的进程不受保护。因此每当保护刚生效时（开机后的首次同步、打开应用保护或浏览器保护、在 KernelSU 中重新启用模块），`bridge.sh` 会结束这些应用的后台进程，下次启动即受保护。前台应用和带前台服务的进程不受影响。

**应用进程。** `GuardHook` 由 LSPosed 注入勾选的应用。它设置默认时区和语言，并拦截电话、订阅、定位、Wi-Fi 和 `Settings` 的相关接口。原生库 `libregionguard.so` 通过 LSPosed 原生钩子接管 libc 的 `__system_property_get` / `read` / `read_callback`。Java 的 `SystemProperties` 也经由这里读取，所以 Java 和原生代码读到的时区、语言、SIM 和地区属性一致。IMEI、IMSI、ICCID 等需要特权权限的标识不拦截：普通应用本来就读不到，返回空值反而和系统行为不一致。系统 UI 和 UID 小于 10000 的进程一律不注入。

**浏览器。** Chrome 和 Edge 每次启动时，hook 在浏览器读取配置之前，从浏览器自己的进程中改写 `app_chrome/Default/Preferences` 里的五个键：两组网页语言、WebRTC 策略、网页定位和传感器权限。改写由浏览器自己的进程完成，文件的属主和 SELinux 标签保持不变。

**首屏时区（Zygisk）。** 网页渲染进程是隔离进程，LSPosed 不会注入。它们由浏览器的应用 zygote（`com.android.chrome_zygote`、`com.microsoft.emmx_zygote`）分叉，启动时自己读取系统时区。ZIP 中的 `zygisk/arm64-v8a.so` 只在这两个 zygote 中工作：把存放 `persist.sys.timezone` 的那一页属性内存换成写入所选时区的私有副本，并设置 Java 默认时区和 `TZ`。之后分叉出的每个渲染进程都会继承这些设置，其他进程看到的仍是真实时区。所选时区由 `bridge.sh` 写入 `renderer-zone` 文件，只在保护生效并且开启了浏览器保护时存在。保存新时区时，`bridge.sh` 会结束这两个 zygote，让下一个渲染进程使用新设置。

## 检查是否生效

- **LSPosed 日志**：每个生效的进程会记录 `active package=… zone=… locale=… property=…`，`property` 是框架层读到的 `persist.sys.timezone`。未生效的进程记录 `inactive` 及原因，例如 `the KernelSU module is off`；如果是 `the KernelSU module has not been synced since this boot`，打开一次 WebUI 即可。
- **检测应用** `dist/regionguard-probe.apk`（`dev.local.regionguard.probe`）：离线读取上面提到的各个接口，不申请网络权限。在 LSPosed 中勾选它，打开即可看到应用实际读到的值。
- **网页**：`tools/diagnostic/` 是一个本地测试页，用 `diagnostic_server.py` 在电脑的回环地址上运行，配合 `adb reverse` 在手机浏览器中打开，可以看到网页读到的语言、时区和 WebRTC 候选地址。

## 停用与还原

1. 在 KernelSU 中关闭或卸载 hush，再重新打开受影响的应用。卸载时会删除 `/data/adb/regionguard`，并停用后台应用、保留它的设置，方便以后重装。
2. 如果之前运行过 `scripts\setup.ps1`，或者用过浏览器保护，可以连上同一台手机后运行：

   ```powershell
   .\scripts\setup.ps1 -Restore
   ```

   它会恢复备份中各应用原来的 AppOps 权限、应用语言，以及 Chrome / Edge 配置里那五个键的原值。期间会强行停止 Chrome 和 Edge，但不会清除登录状态、浏览记录或其他数据，也不会重启手机。备份保存在 `backup/` 中，请勿删除。
3. 之后可以卸载 `dev.local.regionguard` 和 `dev.local.regionguard.probe`。

`dist/regionguard-recovery.zip` 打包了还原脚本、工具 APK 和这台手机的备份，可以单独保存。

包名 `dev.local.regionguard`、模块 ID `regionguard`、日志标签和 `/data/adb/regionguard` 沿用旧名，这样升级时 LSPosed 的作用域和设置都能保留。

[releases]: https://github.com/qjyian0619-hub/hush/releases/latest
