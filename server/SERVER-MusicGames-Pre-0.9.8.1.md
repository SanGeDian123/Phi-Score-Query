# Pre-0.9.8.1 小游戏服务器升级包（不发布 APP 更新）

本包提供开字母、猜曲绘的配套服务：单人、直接双人匹配、2–8 人自定义房间；开字母支持单人/房间选取 1–20 首（匹配固定 10 首）、胜场榜和按曲数区分的用时榜，猜曲绘提供胜场榜。未开启字符显示为 `*`。

服务端基于 Pre-0.9.8.0 已发布源码与 2026-10-28 官网水印改动，仅叠加本次小游戏代码。保留已有服务器行为，继续排除尚未发布的旧定数修正及旧定数热更新代码。兼容 Pre-0.9.8.1 / versionCode 115 APK。三款小游戏的公开匹配上限统一为 300 秒，RKS 猜猜乐等待状态返回固定截止时间。此前 v113 服务器包的匹配上限仍为 120 秒，本次 APK 需搭配此包应用 300 秒规则。

包内包含 Windows x64 后端、对应源码、四份水印模板、Caddy 小游戏路由片段及部署脚本。不含 APK、APP 更新清单、公告、数据库或私密配置；不会触发全体用户的 APP 更新提示。不更新 PWA 或管理站点。

## 部署命令

将 `server-only-upgrade-Pre-0.9.8.1-MusicGames-v115-20261031.zip` 上传到**服务器桌面**，在服务器的**管理员 Windows PowerShell**执行以下完整命令：

```powershell
& {
    $ErrorActionPreference = 'Stop'
    $zip = Join-Path ([Environment]::GetFolderPath('Desktop')) 'server-only-upgrade-Pre-0.9.8.1-MusicGames-v115-20261031.zip'
    $destination = Join-Path $env:SystemDrive ('PSQ-MusicGames-20261031-' + [Guid]::NewGuid().ToString('N').Substring(0,8))
    Expand-Archive -LiteralPath $zip -DestinationPath $destination
    $deploy = Join-Path $destination 'scripts\Deploy-MusicGames-Pre-0.9.8.1.ps1'
    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $deploy -ValidateOnly
    if ($LASTEXITCODE -ne 0) { throw '升级校验失败，已停止。' }
    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $deploy
    if ($LASTEXITCODE -ne 0) { throw '升级失败，请保留错误输出和备份目录。' }
}
```

默认安装目录为 `C:\Services\PhigrosScore`，计划任务为 `PhigrosScore-Backend` 和 `PhigrosScore-Caddy`；后端地址 `http://127.0.0.1:3939`，公网地址 `https://api.plc-liangpi-cup.xyz`。已有两个任务须正常运行，脚本会检查任务归属。安装目录不同时，在两次脚本调用中都加上 `-InstallRoot '实际安装目录'`；其他非默认值分别用 `-BackendTaskName`、`-CaddyTaskName`、`-BackendOrigin`、`-PublicOrigin` 指定。

`-ValidateOnly` 检查包内容、对应源码、安装路径、任务归属和修改后的 Caddy 语法，不写安装文件、不停止服务。正式部署会短暂停止 Caddy 和后端，备份待替换文件，保留现有 Caddy 其余设置并补入 `/api/v2/games/music` 及子路由（16KB 请求体上限），更新 `/source` 对应源码包；启动后检查本机/公网健康以及小游戏接口的未登录拒绝行为。重启会终止内存中的小游戏对局。

备份目录：`C:\Services\PhigrosScore\backup\music-games-时间戳-随机后缀`。部署检查失败时，脚本尝试停止新进程、恢复原服务文件和 Caddy，再启动原服务；回滚异常会显示备份路径和错误。数据库不回滚，避免覆盖升级期间的其他业务数据；新加的空表/索引保留，对旧版服务无影响。

## 服务器资源要求

- 沿用现有 `config.toml` / `secrets.env`、曲库、别名、曲绘和 SQLite，不覆盖现行定数或历史定数 CSV。
- 胜场和用时榜需要启用现有 SQLite 统计存储；后端启动时自动以 `CREATE TABLE/INDEX IF NOT EXISTS` 创建 `music_game_wins` 及索引，无需手动执行 SQL。既有数据库文件不会被升级包替换。
- 猜曲绘需要配置的 `illustration_path/ill/` 中至少有 5 首不同曲名对应的有效 PNG/JPG/WebP/JPEG 图片。默认配置下通常为 `current\backend\resources\ill\ill\`。本包复用服务器现有曲绘，不附带整个曲绘库；只配置远程曲绘 URL 而没有本地图片时，需要先准备本地曲绘。
- 对局状态保存在单个后端进程内；如使用多副本，游戏请求必须落到同一实例。结果保留 15 分钟，累计胜场和最佳用时持久化到 SQLite。

## 验证边界

交付前对隔离源码执行针对性小游戏测试与 Release 构建，验证部署脚本的 Windows PowerShell 5.1 解析、Caddy 路由、模拟升级/回滚及 APP 更新状态保留。包生成与本地验证不代表生产服务器已经部署；真实多设备联机仍需部署后验证。


## v115：存档资料与图片加载后计时

本包将开字母和猜曲绘的参与者名称改为认证账号的存档/资料昵称，头像使用存档官方头像名称对应的图片；RKS 猜猜乐也返回双方的存档头像。头像与昵称不接受客户端自报字段，参与者资料只在该对局的认证接口中返回。

v115 猜曲绘客户端创建游戏时协商 `waitForArtwork=true`，每轮先进入加载阶段。客户端确认当前轮次图片已解码显示后提交 `artwork_ready`，全部在场玩家确认时服务端统一开始 270 秒倒计时和 20 秒线索间隔。旧轮次确认被拒绝，重复确认不延长时间；超过 90 秒仍未完成加载则结束，不计胜场。自定义房间加载期间有成员离开时，只在其余至少两位玩家都完成加载后开始。

旧客户端保留原有即刻开局协议，不会卡在加载页；公开猜曲绘队列按加载确认能力隔离。新协议的自定义房间需要所有参与者使用 v115 或以上客户端。要应用本次加载计时、昵称和头像字段，需部署此包；APK 本身不会发布服务端更新。
