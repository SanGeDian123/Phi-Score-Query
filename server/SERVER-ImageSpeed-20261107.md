# ImageSpeed 服务器升级包 · 2026-11-07

仅替换现有后端 EXE、简约成绩图模板 minimal.svg.jinja 及其对应源码归档。基于已交付 ArtworkFix 版本增量构建；不包含未发布旧定数改动，不替换曲库、曲绘、数据库或运行配置。

包含：标签数量归一化加权、细分词条强弱排名；综合分析图片每维前三张、左右对称词条栏；猜曲绘 JPEG 源图预热；B30/P30/Best N/自定义成绩图复用同版本存档解密与更快的无损 PNG 编码。

APP 版本维持 Pre-0.9.8.1 / 117。独立 APK 由用户手动安装；服务器包不含 APK，不修改 APP 更新或公告元数据，不更新 PWA、后台和标签网页。Caddy 仅作读取校验，全程保持运行。

管理员 PowerShell：把 ZIP 放在服务器桌面后执行：

```powershell
$p=Join-Path ([Environment]::GetFolderPath('Desktop')) 'server-only-upgrade-ImageSpeed-20261107'; Expand-Archive -LiteralPath ($p+'.zip') -DestinationPath $p -Force; powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $p 'scripts\Deploy-ImageSpeed-20261107.ps1')
```

默认安装根目录 C:\Services\PhigrosScore，计划任务 PhigrosScore-Backend / PhigrosScore-Caddy。脚本先检查目录、计划任务归属和原配置，备份后仅停止后端并更新上述三类文件；检查失败自动回滚。未知布局会停止，不自动迁移。可加 -ValidateOnly 只检查。

此文档和本地测试不代表已部署到生产服务器。
