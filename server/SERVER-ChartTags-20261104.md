# 谱面标签与综合分析：服务器升级包

2026-11-04。本包仅更新 Windows x64 后端、对应源码和现有 Caddy 的新增 API 路由；不升级 PWA 或管理站点，不包含 APK，不修改 APP 更新清单或公告。基于 MusicGames-v115 服务器源码叠加本次标签模块与注册/存储改动，保留小游戏、既有图片功能和已发布的旧定数基线。

新增谱面词库、赞成/反对/撤回、新词审核、维度维护与标签合并，以及 P3+B27 综合分析接口。已有 SQLite 启动时增量建表，不替换数据库，无需手工执行 SQL。使用现有账号与管理员令牌。初始词库没有具体谱面关联或投票，首次使用时分析可以显示暂无数据。

## 部署命令

将 `server-only-upgrade-Pre-0.9.8.1-ChartTags-20261104.zip` 上传到**服务器桌面**。在服务器的**管理员 Windows PowerShell**执行：

```powershell
& {
    $ErrorActionPreference = 'Stop'
    $package = Join-Path ([Environment]::GetFolderPath('Desktop')) 'server-only-upgrade-Pre-0.9.8.1-ChartTags-20261104.zip'
    $destination = Join-Path $env:SystemDrive ('PSQ-ChartTags-20261104-' + [Guid]::NewGuid().ToString('N').Substring(0,8))
    Expand-Archive -LiteralPath $package -DestinationPath $destination
    $deploy = Join-Path $destination 'scripts\Deploy-ChartTags-20261104.ps1'
    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $deploy -ValidateOnly
    if ($LASTEXITCODE -ne 0) { throw '升级校验失败，已停止。' }
    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $deploy
    if ($LASTEXITCODE -ne 0) { throw '升级失败，请保留错误输出和备份目录。' }
}
```

默认目录 `C:\Services\PhigrosScore`；计划任务 `PhigrosScore-Backend`、`PhigrosScore-Caddy`；后端 `http://127.0.0.1:3939`，公网 `https://api.plc-liangpi-cup.xyz`。路径不同时，两次脚本调用均补充 `-InstallRoot '实际目录'`。其他参数为 `-BackendTaskName`、`-CaddyTaskName`、`-BackendOrigin`、`-PublicOrigin`。现有两个任务须正常运行。

`-ValidateOnly` 检查包边界、源码、目录、任务归属，以及由服务器现有 Caddy 执行的配置语法解析，不停止任务、不改安装文件。正式执行会备份并替换后端和 `/source` 对应源码归档，向现有 Caddy 补入标签与分析路由，保留其他配置；用户接口上限 1 MB，词库管理接口上限 2 MB。然后检查本机/公网健康、词库/摘要可用性和个人/管理接口的未认证拒绝行为。重启会终止内存中的小游戏对局。

备份位于 `C:\Services\PhigrosScore\backup\chart-tags-时间戳-随机后缀`。失败会尝试恢复原服务文件、源码归档和 Caddy 并重启。数据库不会回滚，新建表和索引保留，避免覆盖用户数据。若自动回滚失败，脚本会明确报告备份路径及错误。

运行时 CSV、曲绘、别名、SQLite、私密配置、会话密钥、PWA 安装目录、APP 更新文件与公告不在替换列表中。源码包中历史 CSV 为已发布基线，不部署到运行资源目录。

## 本地验证

本地独立源码通过 8 项 chart_tags Release 测试及 Windows Release 编译；部署脚本另作 PowerShell 5.1 解析、升级/回滚模拟与包边界检查。最终结果见包内 `VALIDATION.md`。这些检查不代表生产服务器已经升级。
