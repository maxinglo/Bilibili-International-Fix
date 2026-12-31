# B站国际版修复

适用于 Android 版哔哩哔哩国际版（`com.bilibili.app.in`）的 KernelSU 模块，作者 **Maxing**。

**[下载最新安装包](https://github.com/maxinglo/Bilibili-International-Fix/releases/latest)** · [版本记录](https://github.com/maxinglo/Bilibili-International-Fix/releases) · [反馈问题](https://github.com/maxinglo/Bilibili-International-Fix/issues)

## 功能

- 首页推荐在生成卡片前过滤所有含 `ad_info` 字段的卡片。两种播放模式都生效。即使字段为空或 `is_ad=false` 也会过滤，因此部分普通视频也可能不再出现在首页。
- 修复部分视频直达时提示“视频不见了”、UP 主空间投稿缺失、动态中的原视频卡片无法显示等问题。
- 安装时可选择保留原生竖屏模式，或让首页推荐的竖屏视频进入普通详情页。两种模式均包含请求修复。
- 在设备上从已安装的应用重建补丁，应用更新后自动检查兼容性。安装包不含哔哩哔哩 APK。

## 安装

1. 安装哔哩哔哩国际版，准备好可用的 KernelSU 环境。重建期间请预留至少两份 APK 大小的可用空间。
2. 在 Releases 中下载 `Bilibili-International-Fix-v版本号.zip`，不要选择 GitHub 自动生成的 Source code。
3. 在 KernelSU 模块页面选择从本地安装。按提示在 60 秒内按一次音量键。支持标准输入的终端也可以输入数字并回车。
4. 安装完成后重启。切换模式可重新安装同一 ZIP。开机和应用更新会沿用已保存的选择。

| 按键 | 终端输入 | 播放模式 |
| --- | --- | --- |
| 音量加 | 1 | 保留原生竖屏视频流、首页标签和播放页按钮 |
| 音量减 | 2 | 首页推荐进入普通详情页，移除竖屏标签并隐藏独立竖屏按钮 |

输入 `0` 或超时会取消安装。普通播放模式保留视频原始比例、分 P 和普通全屏功能。已有的首页缓存可下拉刷新。

## 工作原理与兼容性

模块修改 Metadata、Device 和受支持的 HTTP 公共参数写入点中的 `mobi_app`。普通播放模式还会在首页卡片解析和页面跳转时处理竖屏入口。未经过这些代码路径的请求不在覆盖范围内。服务端返回结果和应用内部结构可能变化，不能保证所有内容和未来版本都兼容。

模块每 60 秒检查应用安装文件是否变化。重建和重新挂载时可能关闭国际版。修改后的 APK 仅供模块挂载，不能单独安装。原始 APK 保留在底层文件系统。使用前请了解修改第三方客户端可能带来的兼容性和账号风险。

## 状态与卸载

在设备的 root shell 中运行以下命令查看挂载状态和所选模式。

```sh
sh /data/adb/modules/bili_mobi_cn/control.sh status
```

若重建失败，请查看模块目录的 `status.txt` 和 `build.log`。可在 KernelSU 中禁用或移除此模块并重启，以恢复原版客户端。反馈问题前请移除日志中的账号和设备信息。

## 从源码构建

需要 PowerShell 7、JDK 17 或 21、Python 3.10+、Android SDK Platform 36 和 Build Tools 37.0.0。将环境变量指向 JDK 与 Android SDK 后执行以下命令。

```powershell
./build.ps1 -JavaHome $env:JAVA_HOME -AndroidSdk $env:ANDROID_HOME
```

脚本从 Maven Central 获取依赖并按 `dependency-lock.json` 校验 SHA-256。安装包与校验文件输出至 `dist/`。

## 许可

项目代码采用 [MIT 许可证](LICENSE)。第三方依赖的许可和声明见 [notices](notices/DEPENDENCIES.txt)。本项目与哔哩哔哩无隶属关系。
