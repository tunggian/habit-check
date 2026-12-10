# 习惯打卡

习惯打卡是一款 Android 应用。用每周打卡表记录习惯，在桌面小组件里查看本周进度，也可以直接在小组件上打卡。

## 界面截图

每周打卡、月度统计和设置。截图使用演示数据。

<p>
  <img src="docs/screenshots/weekly.png" alt="每周打卡页，显示三项习惯和本周完成记录" width="230">
  <img src="docs/screenshots/statistics.png" alt="统计页，显示累计打卡次数、最长连续记录和月度热力图" width="230">
  <img src="docs/screenshots/settings.png" alt="设置页，显示打卡声效、习惯分类、WebDAV 云端备份和本地备份" width="230">
</p>

## 功能

- 按周查看打卡记录，整理和归档习惯。
- 通过月度统计和热力图回顾完成情况。
- 在本机导出和导入备份，或按需连接自己的 WebDAV 服务同步记录。

## 下载

支持 Android 8.0 及以上。前往 [GitHub Releases](https://github.com/tunggian/habit-check/releases/latest) 下载并安装 APK。

如果手机上已有使用不同签名的旧版，请先在「本地备份」中导出备份，再卸载旧版、安装新版并导入备份。

## 从源码构建

安装 JDK 25 和 Android SDK API 37，在 Android Studio 中打开项目并配置 SDK，或在终端设置 `ANDROID_HOME` 指向 SDK 目录。

```sh
./gradlew assembleDebug
```

Windows PowerShell 中运行 `.\gradlew.bat assembleDebug`。构建产物位于 `app/build/outputs/apk/debug/`。

## 维护方针

后续维护以修复 Bug 为主。默认不增加新功能，只有在确实有必要时才考虑新增，保持应用简洁，专注于习惯打卡。
