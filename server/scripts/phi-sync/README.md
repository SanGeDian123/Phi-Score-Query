# PSQ 正式服曲库同步

Windows 任务 `PSQ-PhiSync` 由 SYSTEM 按北京时间运行。每 5 小时检查一次，跨日连续计时，周五保持相同频率。重新运行安装脚本后从当前时间起算。使用 Node.js 24 和系统 curl，从 [Phi-Plugin main](https://github.com/Catrong/phi-plugin/blob/main/resources/info/info.csv) 获取制表符文件，下载失败重试 GitHub Contents API。上游发布、缓存和网络均会影响延迟。

在管理员专用目录 `C:\Services\PhigrosScore\phi-sync` 放置 sync.mjs。仅 SYSTEM 和 Administrators 可写。首次安装前在此目录运行 `node sync.mjs` 预览差异，确认后用管理员 PowerShell 运行 install.ps1。已有任务再次运行安装脚本时会备份任务 XML 并仅更新触发器。后端本地地址为 127.0.0.1:3939，须开启本地曲库热加载并关闭 info_base_url。

- 仅添加新 ID 和两份 CSV 均为空的难度。保留已有定数、名称、别名和回溯库。上游需提供完整 EZ、HD、IN，AT 可空。单次涉及超过 30 首或格式异常时停止本轮写入。
- 变更前备份两份文件到 backups 下的时间戳目录，成功后写入 changes.json。逐文件替换，接口验证失败则恢复原文件。若进程中断，下次运行先根据 pending.json 恢复。出现并发编辑冲突时需人工核对。
- 查看最近结果可运行 `Get-Content C:\Services\PhigrosScore\phi-sync\status.json -Encoding UTF8`。暂停用 `Disable-ScheduledTask PSQ-PhiSync`，恢复用 `Enable-ScheduledTask PSQ-PhiSync`。手动维护曲库前先暂停并等待正在执行的任务结束。
- 回放测试用 `node test.mjs ..\current\backend\info sample.tsv`，sample.tsv 为上游原始文件。测试只在内存中模拟缺少 4.1.0 新曲和 AT 的情况。


## 新曲曲绘

将 art.mjs 与 sync.mjs 放在同一目录。每轮同步会读取 backups 下的 changes.json，仅为自动新增的曲目补齐 phi-plugin-ill 主分支中的 illLow、ill 和 illBlur。保留这些记录以支持后续补图。已存在的文件不会覆盖。每轮最多下载 12 个文件，最多 4 个并发请求。图片缺失时后续轮次会重试，曲库更新独立生效。status.json 的 art 字段记录本轮下载、失败和待补数量。可用 node art.test.mjs 运行离线测试。
