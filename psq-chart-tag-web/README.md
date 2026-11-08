# PSQ 谱面标签整理

面向所有访客的独立谱面标签网页。打开即显示曲库，无需账号或管理员令牌。

- 固定白日主题，EZ/HD/IN/AT 按钮统一使用主题蓝色；手机单栏并使用整页滚动，横屏时避免中间列表拦截滑动；平板与电脑双栏，弹窗内容可独立滚动。
- 搜索曲名、别名、曲师或 ID，按难度、待补充/已标注筛选。
- 点击标签名称快速赞成，也可反对或撤回；即时显示操作结果，停用标签隐藏。
- “新增标签”填写名称和建议能力维度，目标固定为当前谱面；提交成功显示“标签申请已提交，等待审核”。审核前不进入词库或分析，审核通过后计入申请者对目标谱面的赞成票。
- 页面可见时每 10 秒同步，离线暂停写入。所有弹层均在页面内。
- 浏览器请求使用 AbortController 与计时器兼容旧版浏览器，不依赖 AbortSignal.timeout；25 秒超时覆盖响应内容读取，投票和申请失败不自动重发。

## 匿名投票

浏览器自动获得服务端签发的独立匿名标识，保存在仅此路径可用的 HttpOnly、SameSite=Strict Cookie 中，HTTPS 部署设置 Secure。有效标识刷新时续期一年；后端以 `chart-tag-visitor:` 命名空间保存投票，与 APP 账号及旧管理员票分开。重复请求不重复计票，切换或撤回仅影响自己的票。网页服务重启不丢失浏览器标识及 SQLite 中的投票。

这是一浏览器一份票，并非一真人一份票；更换浏览器、清除 Cookie 或标识过期会视为另一位访客。没有账号恢复或跨端合并。净支持数大于零生效，沿用原有标签权重和低样本规则。

匿名标识由既有服务端会话密钥签名，并限定独立签发者/用途，不能用于 APP 登录或管理员接口。不在网页中嵌入管理员密钥。词库维护、审核、合并等后台操作继续校验管理员权限。新标签申请沿用每个身份每天最多 20 条的限制，网页对每个匿名标识每分钟最多受理 120 次写入。

## 本地运行

Node.js 22.13.0 或更新版本，无第三方依赖：

```powershell
node server.mjs
```

访问 `http://127.0.0.1:4177/internal/chart-tags-4f9e6a12b83d/`。默认连接正式 PSQ API；必须先升级本包的配套后端。旧后端下可浏览公开曲库，匿名标注与申请会显示升级提示。测试及预览使用隔离模拟服务，不写生产数据。

自定义时复制 config.example.json 到自选位置，修改 upstream 为目标后端、origin 为实际浏览器源站，再执行 `node server.mjs --config '配置文件完整路径'`。不要在配置中填写管理员令牌。生产沿用后端已配置的会话密钥，不需要新增私密配置。

## 服务器安装与升级

完整包同时更新配套后端和独立网页。在服务器解压目录的管理员 PowerShell 中执行：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Install-ChartTagTool.ps1
```

加 `-ValidateOnly` 仅校验，不修改安装文件或任务。

- 原有后端目录：`C:\Services\PhigrosScore`，任务 PhigrosScore-Backend、PhigrosScore-Caddy。
- 网页目录：`C:\Services\PSQChartTagWeb`，任务 PSQ-ChartTagWeb，只监听 127.0.0.1:4177。
- 访问地址：`https://phiscorequery.top/internal/chart-tags-4f9e6a12b83d/`。

保留现有网页地址、旧定数工具、PWA、完整管理后台、数据库、曲库、曲绘、公告、私密配置、APK 和 APP 更新清单。安装前检查任务归属与 Caddy 配置，并备份将替换的后端、对应源码、网页和路由；不发布 APP 更新。安装会重启有关服务，内存中的小游戏对局会结束。

原管理员标注保留，不自动转给匿名访客。更新后无需输入令牌，新访客的票独立计数。

默认 Caddy 必须存在独立的 phiscorequery.top 站点块。非标准 Node 路径可加 `-NodePath '完整路径'`；自定义安装路径使用 -BackendInstallRoot 与 -ToolInstallRoot。

后端和网页分别备份与回滚：后端在原安装的 `backup\chart-tags-*`，网页在 `backups\*`。若网页安装失败，已成功升级的兼容后端保留，网页安装器尝试恢复旧网页与 Caddy，不回滚 SQLite 或覆盖用户数据。

## 接口与验证

公开读取沿用 /chart-tags/catalog、/chart-tags/summary 和曲库接口。新增：

- POST /api/v2/chart-tags/community/session：签发或续期浏览器匿名标识。
- GET/PUT /api/v2/chart-tags/community/chart：读取/设置自己的匿名票。
- POST /api/v2/chart-tags/community/proposals：提交待审新标签。

网页同源代理将标识保存在 HttpOnly Cookie，不在 JSON 中返回给前端脚本，也不代理审核或词库维护接口。

运行 `node --test test/service.test.mjs`。配套后端执行标签模块测试。构建先运行 server/scripts/Build-ChartTagsPublicPackage-20261107.ps1，再运行 server/scripts/Build-ChartTagPublicToolPackage-20261107.ps1 并通过 -ValidationFile 指定报告；默认输出在 D 盘。

本地检查及交付边界见包内 VALIDATION.md；本地验证不代表已部署生产。
