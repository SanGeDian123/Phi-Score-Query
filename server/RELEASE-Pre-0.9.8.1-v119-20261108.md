# Pre-0.9.8.1 / V119 统一发布包

包含 Android V119 最新签名 APK、官网/PWA Pre-0.9.8.1-web.4+20261108，以及配套 Rust 后端与对应源码。运行部署脚本会正式更新 APP 的 latest.json，现有较旧 APP 可收到更新；官网会同步显示下载与更新内容，PWA Service Worker 按新构建标识更新。

包含单曲合并、谱面标签与审核接口、综合分析和图片导出、3,000 名排行榜、课题等级刷新，以及开字母/猜曲绘。两款小游戏答案支持忽略大小写、全半角、空白与标点，接受曲名或别名中至少两个有效字符的连续片段；已有单字名称/别名仍可精确匹配。多人猜曲绘等待全部活跃玩家完成加载后再显示。

APK 保持 versionCode 119 / Pre-0.9.8.1；包含 2026-11-08 曲绘加载、多人展示和 Leave All Behind AT 详情修复。

## 部署

将 server-upgrade-Pre-0.9.8.1-v119-20261108.zip 放到服务器桌面，在管理员 PowerShell 执行以下一行（包含解压）：

```powershell
$p=Join-Path ([Environment]::GetFolderPath('Desktop')) 'server-upgrade-Pre-0.9.8.1-v119-20261108'; Expand-Archive -LiteralPath ($p+'.zip') -DestinationPath $p -Force -ErrorAction Stop; powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $p 'scripts\Deploy-Release-v119-20261108.ps1')
```

默认安装目录 C:\Services\PhigrosScore 与 C:\Services\PSQWeb；任务名 PhigrosScore-Backend / PhigrosScore-Caddy / PSQ-Web。部署前校验目录、任务归属、包版本和 Node 语法，备份后依次升级后端与 PWA，验证公网新版本及完整 APK 可下载后，最后发布 APP 更新清单。失败自动尝试回退。可给脚本加 -ValidateOnly 仅校验，不改文件或任务。

保留数据库、secrets.env、所有运行配置、曲绘、曲库、旧定数、PWA .env / 整个 .runtime / 会话密钥 / 日志、管理后台、独立标签网页和公告。仅替换简约图模板，保留其他图模板与自定义 JSON。Caddy 只读校验，全程保持运行。

安装布局或任务归属不符时会停止，不自动迁移、不终止未知进程。服务器需要现有 Node.js 22.13.0+ 及对应计划任务。后台与 PWA 会短暂重启；若 APP 公网清单已是 119 或更高，脚本会停止以避免覆盖已发布版本。

安装包与服务器升级包通过 GitHub Release 提供；GitHub 发布不会自动执行生产部署。SHA256 仅用于 APP 更新协议必须的完整性字段，不另做冗余哈希清单。
