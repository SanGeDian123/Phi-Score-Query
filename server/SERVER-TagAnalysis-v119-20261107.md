# V119 综合分析服务器升级包

配套 Android Pre-0.9.8.1（versionCode 119）。继承已交付 ImageSpeed 包的图片性能和猜曲绘优化，新增全存档细分词条取样、投票平滑、难度校正、少样本保留及明确空状态。算法版本 best30-tags-v4-full-save，页面和导出图使用同一分析结果。

仅替换现有后端 EXE、简约成绩图模板 minimal.svg.jinja 及对应源码归档。不包含 APK，不发布 APP 更新，不修改更新清单或公告，不更新 PWA、后台和标签网页；保留数据库、配置、曲库、曲绘、旧定数和其他模板。Caddy 只读取校验，保持运行。

把 ZIP 放到服务器桌面，在管理员 PowerShell 执行以下一行（包含解压）：

```powershell
$p=Join-Path ([Environment]::GetFolderPath('Desktop')) 'server-only-upgrade-TagAnalysis-v119-20261107'; Expand-Archive -LiteralPath ($p+'.zip') -DestinationPath $p -Force; powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $p 'scripts\Deploy-TagAnalysis-v119-20261107.ps1')
```

默认安装目录 C:\Services\PhigrosScore，后端任务 PhigrosScore-Backend，代理任务 PhigrosScore-Caddy。脚本先校验目录和任务归属，备份后仅重启后端，失败自动回滚；布局不符时停止，不自动迁移。可添加 -ValidateOnly 只校验。

本包不改变数据库结构，保留原有标签、审核记录及投票。本地构建与脚本验证不代表已经部署；APK 由用户手动安装。
