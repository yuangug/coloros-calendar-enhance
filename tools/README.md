# CourseAlarm 验证工具

以下命令从 **CourseAlarm 工程根目录**运行。先根据要查的问题选脚本：拾光使用的是**模块 APK**，宿主接口检查使用的是**日历 APK**，两者不能互换。

| 要检查什么 | 入口 | 运行条件与结果 |
| --- | --- | --- |
| 拾光学校索引、网页交互、课程转换和 XIT 学期作息 | [run_shiguang_checks.py](run_shiguang_checks.py) · [导入规则](../docs/shiguang-import-ui.md) | 电脑本地，需 Python、Node.js、JDK 21、`org.json:json:20240303` 的 JAR 和由同一份源码构建的模块 APK。使用离线样例，不登录学校网站。 |
| 课程实时活动、保留时间和连堂课的课间进度 | [run_live_checks.py](run_live_checks.py) · [用例与验证范围](livecheck/README.md) | Python 和 JDK 21；检查时间计算，不向手机发通知。 |
| 日历冷启动并发、课表超时和周次选择 | [run_table_load_checks.py](run_table_load_checks.py) | Python 和 JDK 21；模拟 24 个请求、15 个存储线程和启动回调，检查重试、迟到结果和学期边界。不读写实际课表。 |
| 日历类、方法和资源，或实时活动签名模板 | [verify_host_apks.py](verify_host_apks.py) · [verify_live_apks.py](verify_live_apks.py) | 在电脑上读取本地日历 APK，可按版本生成报告。见[宿主兼容记录](../compatibility/README.md)。 |
| 旧版及新版日历导入界面 | [verify_transfer_ui.py](verify_transfer_ui.py) | `python tools/verify_transfer_ui.py --aapt2 "路径/aapt2.exe" --apk "路径/日历.apk"`，可重复指定 `--apk`。检查实际布局根控件及继承方法，报告可用的原生模糊重载和卡片圆角。 |
| 存储后端的批量写入与回滚 | [verify_backend_transactions.py](verify_backend_transactions.py) | 需指定已连接设备；在独立进程中用内存数据测试宿主批处理，不打开真实课表数据库。 |

例如，在已设置 `JAVA_HOME` 的 PowerShell 中：

```powershell
python tools/run_live_checks.py --jdk "$env:JAVA_HOME"
python tools/run_table_load_checks.py --jdk "$env:JAVA_HOME"
```

要检查拾光，请将示例中的 JAR 换成本机路径，先用当前源码构建调试 APK：

```powershell
.\gradlew.bat :app:assembleDebug
python tools/run_shiguang_checks.py --jdk "$env:JAVA_HOME" --json-jar "C:/deps/json-20240303.jar" --apk "app/build/outputs/apk/debug/app-debug.apk"
```

厦门工学院后台同步另有两个隔离检查。设置 `XIT_LOCAL_PW` 为 Playwright 包目录、`XIT_CHROME` 为 Chromium 或 Edge 可执行文件后运行 `node tools/shiguangcheck/xit-sync.cjs`，会在本机拦截全部请求，验证教务菜单、内嵌页面、学期查询和网络错误。手机上的 WorkManager、课表目标切换和 WebView 会话可用以下命令检查；测试 APK 有独立包名，所有课程和会话均为合成数据：

多校回归：在 `python tools/run_shiguang_checks.py` 的原参数后加 `--browser`，使用上述两个环境变量运行北邮、济源职业技术学院、北部湾大学原版适配器及厦门工学院本地适配器的浏览器回放。覆盖菜单中的内嵌课表、按绑定学年请求、学期顺序调整、接口异常及拒绝跨站恢复；不需要学校账号。省略此参数时只运行 Node 和 JVM 检查。

```powershell
.\gradlew.bat --project-cache-dir build/sync-probe/gradle-cache -I tools/shiguangcheck/android/probe.gradle :app:assembleDebug
adb -s $serial install -r build/sync-probe/android/outputs/apk/debug/app-debug.apk
adb -s $serial shell am instrument -w io.github.yuangug.coursealarm.synccheck.dev/com.lcodexs.coursealarm.AutoSyncDeviceChecks
adb -s $serial uninstall io.github.yuangug.coursealarm.synccheck.dev
```
