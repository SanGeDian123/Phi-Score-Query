# 曲绘修复与猜曲绘本地处理升级

本包基于已交付的 AnalysisExport-20261107，只增量更新猜曲绘完整源图接口、裁切参数和有容量限制的源图缓存。仅替换后端 EXE 和对应源码包；不改 Caddy 配置、数据库、现有定数/曲绘、PWA、管理网页、APP 更新清单或公告。APK 单独交付，需手动安装；本次不发布线上更新。

## 猜曲绘

每轮在 loading 阶段下载一次完整曲绘（960×540）并解码准备，显示首帧后仍通过原 artwork_ready 流程开始计时。展开、模糊和完整揭晓都在 APP 本地完成，阶段变化不再请求图片。服务端仍管理计时、阶段、得分和轮次。

状态新增 artworkSource={round,cropX,cropY}。GET `/api/v2/games/music/{id}/artwork?source=full&round=N` 只向当前对局成员提供当前轮次图像，轮次不符返回 409，不提供未来轮次或曲目 ID。源图在服务端合并并发生成，缓存最大 32 MB、10 分钟，响应保持 private/no-store。原 artwork 请求继续返回服务端裁切图片；新 APP 遇到旧服务器时沿用原流程。

## 部署

将 `server-only-upgrade-ArtworkFix-20261107.zip` 放在服务器桌面，用管理员 PowerShell 执行以下一行（含解压），默认安装目录 `C:\Services\PhigrosScore`：

```powershell
$p=Join-Path ([Environment]::GetFolderPath('Desktop')) 'server-only-upgrade-ArtworkFix-20261107'; Expand-Archive -LiteralPath ($p+'.zip') -DestinationPath $p -Force; powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $p 'scripts\Deploy-ArtworkFix-20261107.ps1')
```

升级前校验包内容、任务归属、现有 Caddy 语法与源码位置，再备份和重启后端；失败时回滚。Caddy 仅用于只读校验，始终不停止、不改写配置。`-ValidateOnly` 可只验证且不修改安装文件或任务。本说明不代表已经执行生产部署。
