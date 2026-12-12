# PerfMon

Android 性能采集探针 + 局域网实时看板。探针端采集 CPU / GPU / 内存 / 存储 / 网络数据，通过局域网推送，任何能打开浏览器的设备（手机、平板、电脑）都能查看实时看板。

无 root，依赖 [Shizuku](https://shizuku.rikka.app/)（adb 权限）读取被 SELinux 拦截的 sysfs 节点。

## 模块

| 模块 | 说明 |
| --- | --- |
| `core` | 纯 JVM 解析层：`/proc/stat`、`/proc/meminfo`、KGSL `gpubusy`、网络速率、存储用量；NDJSON 编解码。含单元测试 |
| `app` | 探针端 APK（`com.perfmon`）：前台采样服务、Shizuku UserService、TCP 看板服务、mDNS 注册、内嵌 Web 看板 |
| `viewer` | 看板端 APK（`com.perfmon.viewer`）：横屏全屏加载探针对应的看板页面 |
| `cli` | 桌面端命令行，直接读本地 `/proc` 做协议调试 |

## 采集项

- **CPU** — 总占用率、核心数、各核当前频率
- **GPU** — 占用率（KGSL `gpubusy` 自重置计数器）、型号、频率
- **内存** — 已用 / 总容量
- **存储** — 已用 / 总容量
- **网络** — 上下行速率

> 存储实时 IO 速率未实现：目标机型（Android 12 / 无 root）上 `/proc/diskstats`、`/sys/dev/block/*/stat`、`/proc/uid_io/stats` 全部返回空，无可用数据源。

## 数据通路

探针在 `:8787` 上提供以下端点：

| 端点 | 说明 |
| --- | --- |
| `GET /` | 内嵌 Web 看板 |
| `GET /ws` | WebSocket，200ms 推送一帧 JSON |
| `GET /stream` | NDJSON 长连接，每行一帧，便于脚本消费 |

同时通过 mDNS 注册 `_http._tcp`，看板端可自动发现探针。局域网内直接用浏览器打开 `http://<手机IP>:8787` 即可。

## 构建

前置：JDK 17、Android SDK（compileSdk 35）。

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
echo "sdk.dir=$ANDROID_HOME" > local.properties

gradle :core:test :app:assembleDebug :viewer:assembleDebug
```

产物：

- `app/build/outputs/apk/debug/app-debug.apk` — 探针端
- `viewer/build/outputs/apk/debug/viewer-debug.apk` — 看板端

## 使用

1. 安装 `app-debug.apk`，通过无线调试启动 Shizuku，在 App 内授予 Shizuku 权限（CPU / GPU 需要）。
2. 点「电池白名单」，避免系统在后台冻结采样。
3. 点「启动探针」，页面顶部会显示看板地址。
4. 同一局域网内任选一种方式查看：
   - 浏览器打开该地址
   - 安装 `viewer-debug.apk`，横屏即为一屏看板
   - `curl -N http://<IP>:8787/stream` 用脚本消费

## 关键实现说明

- **Shizuku UserService**：`ProbeShellService` 直接继承 `IProbeShell.Stub()`，由 Shizuku 以 shell 身份实例化，不注册到 Manifest。AIDL 接口变更时必须递增 `UserServiceArgs.version()`，否则会复用旧进程并抛 `AbstractMethodError`。
- **KGSL `gpubusy`**：返回的是「读取即重置」的窗口计数器，直接拿两个数相除得到占用率，不能做差分。
- **电池白名单**：优先用 Shizuku shell 执行 `cmd deviceidle whitelist` 与两条 `appops`，再用 `PowerManager.isIgnoringBatteryOptimizations` 回读校验；失败才回退系统对话框。

## License

MIT
