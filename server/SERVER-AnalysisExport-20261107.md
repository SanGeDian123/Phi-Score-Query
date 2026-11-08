# 综合分析图片服务器升级包

基线：已交付的 ChartTagsPublic-20261107。仅增量加入综合分析图片导出和每维完整贡献谱面列表；保留原代表谱面及全部账号、访客和管理员标签接口。

本包只替换后端 EXE、对应源码压缩包，并在现有 Caddy 的谱面标签白名单增加 `/api/v2/analysis/comprehensive/image`。不包含 APK，不写 APP 更新清单或更新公告，不更新 PWA、管理后台或标签网页。不覆盖 SQLite、账号、标签数据、环境密钥、现有配置、定数 CSV、字体和曲绘。APP 安装包单独交付，版本沿用 Pre-0.9.8.1 / 117，不发布更新。

## 部署

将 `server-only-upgrade-AnalysisExport-20261107.zip` 放在服务器桌面，用管理员 PowerShell 执行下列一行命令（含解压）。解压到桌面独立目录，然后调用升级脚本，默认安装目录 `C:\Services\PhigrosScore`：

```powershell
$p=Join-Path ([Environment]::GetFolderPath('Desktop')) 'server-only-upgrade-AnalysisExport-20261107'; Expand-Archive -LiteralPath ($p+'.zip') -DestinationPath $p -Force; & (Join-Path $p 'scripts\Deploy-AnalysisExport-20261107.ps1')
```

部署会校验包内容、现有任务归属和 Caddy 语法，再备份、停止所属任务、替换并重启；本地和公网健康检查与新接口鉴权检查不通过时回滚。无法识别现有自定义路由/任务时停止，不覆盖未知配置。脚本不会连接远程主机或发布 APP/PWA。

先验证且不写服务器文件：

```powershell
& '.\scripts\Deploy-AnalysisExport-20261107.ps1' -ValidateOnly
```

## 接口

- `GET /api/v2/analysis/comprehensive`：每维保留 `representatives`，新增全部 `contributors`（含最终权重），按 RKS 降序；计算口径仍为去重 P3+B27。
- `GET /api/v2/analysis/comprehensive/image`：已认证账号，输出图片；`time_rewind=true` 不允许。版本不匹配返回 409；不缓存个人图片响应。
- 图片复用服务器已有的字体、头像及曲绘，显示存档玩家信息。头像或曲绘资源缺失时使用原 BP30 的降级规则。

此包仅完成本地构建与隔离验证，不代表生产部署或真机验收。
