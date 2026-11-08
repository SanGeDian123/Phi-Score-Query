# PSQ 官网网址水印升级（2026-10-28）

本包只更新 Rust 图片渲染与网页版水印。基线为已发布的 Pre-0.9.8.0（796c817），未包含尚未发布的旧定数修正及旧定数热更新代码。

- 所有 PSQ 图片水印追加 `https://phiscorequery.top/`。
- 时间回溯 B19、Phi-Plugin B30/P30（含自定义）和网页版签到图：网址另起一行。
- 单曲图：网址与版本信息同行。其余 B30/P30 和 Best N 保持同行。
- 网页版构建号：`Pre-0.9.8.0-web.2+20261028-WatermarkURL`。

升级保留现有定数 CSV、曲库、数据库、私密配置、APP 更新清单/APK、公告、Caddy、网页版 Node 服务、开放设置、`.env`、整个 `.runtime` 与会话密钥。源码压缩包内保留编译所需的已发布基线 CSV，运行升级文件不包含任何定数 CSV。

APP 本地生成的单曲图、签到图需将来更新 APK 才能应用对应水印，本包不构建或发布 APP。APP 从后端重新生成的成绩图会使用新水印；已缓存的旧图片需要重新生成。

## 部署

将 `server-only-upgrade-Pre-0.9.8.0-WatermarkURL-20261028.zip` 上传至服务器桌面，在服务器管理员 PowerShell 执行：

```powershell
& {
$ErrorActionPreference = 'Stop'
$zip = Join-Path ([Environment]::GetFolderPath('Desktop')) 'server-only-upgrade-Pre-0.9.8.0-WatermarkURL-20261028.zip'
$destination = Join-Path $env:SystemDrive ('PSQ-Watermark-20261028-' + (Get-Date -Format 'HHmmss'))
Expand-Archive -LiteralPath $zip -DestinationPath $destination
$script = Join-Path $destination 'scripts\Deploy-PSQ-Watermark-20261028.ps1'
& powershell.exe -NoProfile -ExecutionPolicy Bypass -File $script -ValidateOnly
if ($LASTEXITCODE -ne 0) { throw '升级校验失败，已停止。' }
& powershell.exe -NoProfile -ExecutionPolicy Bypass -File $script
if ($LASTEXITCODE -ne 0) { throw '升级失败，请保留错误输出和备份目录。' }
}
```

默认安装路径是后端 `C:\Services\PhigrosScore`、网页版 `C:\Services\PSQWeb`；计划任务分别为 `PhigrosScore-Backend` 与 `PSQ-Web`。路径不同时，在两次脚本调用中同时添加 `-InstallRoot '后端实际路径' -WebInstallRoot '网页版实际路径'`。可添加 `-Component Backend` 或 `-Component PWA` 单独升级组件。

脚本先验证路径、包内容及任务归属；`-ValidateOnly` 不写安装文件、不停止任务。正式执行会备份所有待替换文件，重启所选服务，检查本机/公网健康及网页版版本；失败时尝试恢复文件和原任务状态。备份位于各安装目录的 `backup\watermark-url-时间戳-随机后缀`。不修改 Caddy、任务定义或 Node 服务代码。

本包已经过本地构建和模拟安装验证；生成升级包不代表已部署至生产服务器。
