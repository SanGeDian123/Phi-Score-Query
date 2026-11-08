# 单曲、谱面标签与综合分析

## Pre-0.9.8.1 / V119 发布

当前发布包含 Android V119、PWA web.4 及配套后端。APP 更新清单与官网数据在执行服务器部署脚本后同步；GitHub 发布不会自动部署。以下保留各阶段实现与本地交付记录，当前范围以 [统一发布说明](../server/RELEASE-Pre-0.9.8.1-v119-20261108.md) 为准。

2026-11-03。本次实现保留当前工作区其他功能；不提交、推送或部署。

## 用户端

Android 与 PWA 的单曲默认显示谱面，按定数降序分组；切换曲目视图可查看全部难度成绩。全库搜索支持曲名、别名、曲师和 ID，等级与难度多选、多个标签全部匹配在同一谱面上生效。没有游玩记录的曲目仍可浏览。Android 进入详情从顶部展示，不自动下滑；PWA 仍定位对应难度。返回保留筛选、视图与位置。保留已有成绩图、曲绘和 Android 播放练习入口。

详情“谱面信息”按难度显示净支持数大于零的标签，投票弹窗可查看有争议的标签。投同一状态不会重复计票，再点当前状态撤回。新词需填写名称、建议维度及当前目标谱面，审核前不生效。初始词库含 20 种技巧及短定义，没有预填具体谱面标签或投票。测试中的模拟关联只存在于测试夹具。

更多 → 成绩工具 → 综合分析。时间回溯继续使用旧定数，统一入口为单曲；新投票与分析只在现行模式开放。旧服务器返回 404 时新功能降级，原有浏览保持可用。缓存按账号隔离；离线只读最近数据。

Android 每维默认显示 3 张代表谱面，通过“展开全部”显示该维全部贡献谱面，支持收起与打开对应难度。新版响应保留 `representatives`，新增完整 `contributors`（曲目、难度、RKS、最终权重）；旧接口没有新字段时继续显示原代表谱面。

Android 支持生成“Phigros 综合实力分析”长图，采用已确认的 Phi-Plugin BP30 玩家信息栏、缩至 84% 的能力倾向雷达及每维 RKS 前 3 张贡献谱面，按维度分组、每行最多 3 张。雷达左右分别列出“擅长词条”和“薄弱词条”的细分标签各至多 3 项；水印末尾固定显示“谱面标签数据较少，结果仅供参考”。缺项不补值或绘制完整填充；初步结果保留标识。长图可滚动预览、放大、保存相册和分享，沿用主题字体；不显示坐标范围文案。

2026-11-07 高清优化版：APP 直接使用当前分析和成绩快照本地绘制，不再调用服务器图片端点、重新拉取存档和昵称或等待渲染队列。导出宽度 3600，全部文本和雷达按设计坐标原生 3 倍绘制，使用无损 RGB PNG；每次只分配 384 行位图，通过一个 zlib 流分段写入 AtomicFile，避免整张超长位图和 PNG 字节数组同时占内存。进入分析页预取曲绘原文件，生成时校验完整性并重试，缺少必要曲绘就提示失败，保留已成功缓存的文件供重试复用。离线可使用完整缓存生成。分析与成绩存档版本不一致、完整贡献列表或成绩缺失时提示刷新，拒绝生成不完整报告。

预览通过 BitmapRegionDecoder 按可见区域读取同一导出文件，支持双指连续缩放与纵横拖动。保存相册在 IO 线程复制原 PNG，分享使用 PNG 文件附件，不截图、不二次压缩；分图保存及分享已取消，仅保留一张无损 PNG。账号、存档、标签/配置和算法隔离规则保留。页面入场、雷达初次展开/模式切换、列表增删和贡献谱面展开/收起均使用 appTween/appSpring，遵守系统动画缩放设置。导出本身不需要新服务器接口；猜曲绘完整源图需配套 ArtworkFix 服务端。不更新 PWA 或发布 APP 更新。

## 分析规则

后续曲绘修复版将素材读取改为预取并验证高清原文件，失败重试，缺失任何必要曲绘都拒绝生成；不再以部分素材或 UI 缩略图作为最终成品。原图在磁盘缓存，绘制时最多解码 3 张，避免长报告同时占用几十张大图。旧缺图缓存通过 `local-hd-v5-full-save-tags-3600` 渲染版本失效。

导出雷达能力名称由 27 调整为 23（七八维由 24 调整为 20），贡献区能力名称由 27 调整为 24；RKS 数值字号保持不变。APP 当前版本为 Pre-0.9.8.1 / 119。

预览改为双指连续缩放（含焦点保持）和拖动，取消缩放按钮，读屏提供缩放动作。导出取消分图机制，仅保存单张长图或分享原文件。保留双指缩放、原文件附件读取权限以及相册保存直接复制 PNG 的方式。

V119 算法版本为 `best30-tags-v4-full-save`。五维图继续复用 P3+B27，按曲目 ID＋难度去重；细分词条读取完整存档，使用当前曲库定数和现有单谱 RKS 算法。未知谱面、无定数、无效 ACC 和未游玩记录不纳入；已游玩的低评级或零 RKS 成绩保留，不按评级预先排除。

有效标签需启用、审核通过且净支持数大于零。平滑可信度 `c=(agree-disagree)/(agree+disagree+2)`；同谱面维度权重为 `sum(c*m[d])/sum(所有有效标签对当前维度的映射权重)`，分母不含可信度。等票数、等映射时 3 个底力标签和 1 个多指标签保持 3:1 的相对贡献，但单票标签绝对权重较低；重复 ID 不重复累加。维度仍为加权平均 RKS；缺项为 null，不填零。维度少于 3 张谱面或 3 位支持者时不判明确短板。

每个细分词条选取完整存档中 RKS 最高的最多 5 张不同谱面，展示 `sum(c*RKS)/sum(c)`。每张谱面以本人定数 ±0.3 内、不含该词条的最多 5 张最佳成绩为对照，至少 3 张时以 `mean(RKS/定数)*当前定数` 为基线；不足时使用本人全存档前 30 张的 RKS 均值并限制在当前定数以内，同时标记缺少难度对照。排序值 `sum(c*(RKS-基线))/(sum(c)+2)`，两个中性伪样本将低样本与低可信度结果向零收缩，不修改展示的真实等效 RKS。

少于 3 张样本、3 位不同支持者或缺少难度对照时标为 preliminary，仍参与相对排序；薄弱侧显示待验证，不直接认定明确短板。两侧各取至多 `min(3,floor(词条数/2))` 项、互不重复；边界同分时减少数量，避免同分任意拆到两边。只有一项返回 single，完全持平返回 tied 并展示已识别词条；分差小于 0.05 返回 close 并保留排名、标记表现接近。不再使用高低于词条均值 0.005 的硬门槛。

新增 `tagStatus`（ready/close/single/tied/no_tags/no_scores）、`tagSampleCount`、`tagSuggestions`；TagStat 新增 `rankingScore`、`difficultyMatched` 和选取的 `representatives`。旧服务器缺字段时客户端显示升级提示；无标签时提供谱面详情添加入口。页面和本地/服务端导出读取同一结果，缓存按账号、完整存档样本与定数、存档时间、词库/投票、算法和渲染版本隔离。离线显示最近缓存。

实力视图从零起算，上限为当前曲库最高定数向上取整。Android 默认新增“倾向”视图：以有数据维度的均值为虚线基准，最小范围为均值 ±0.50 RKS；较大的偏差保留 15% 余量并按 0.25 RKS 扩展范围。倾向图同时标出原始等效 RKS 与偏离均值的数值，切换“实力”可看绝对数值图；切换只改变显示，不改变能力值与优势/短板判定。图内标签和数字通过 Compose TextMeasurer 使用 APP 的主题字体。没有数据返回 null，并显示“—”；缺项时不填充完整多边形。每维少于 3 张谱面或 3 位不同支持者标记初步，不参与优势/短板判定。可靠维度至少两项且最高与最低相差至少 0.05 RKS 时分别标记相对优势与短板。结果来自最佳成绩样本，方法说明置于 info 弹层。代表谱面显示该维度最高 RKS 的至多 3 张。

## API

统一前缀 `/api/v2`。字段为 camelCase，查询参数为 snake_case。个人接口使用现有 Bearer 会话，用户身份取自服务端认证，客户端不提交账号 ID。管理接口沿用 `X-Admin-Token`。新增响应为 `private, no-store`。

| 方法与路径 | 输入 / 输出 |
| --- | --- |
| GET `/chart-tags/catalog` | `{version,dataVersion,dimensions:[{id,name}],tags:[{id,name,description,weights:{dimensionId:number},active}]}` |
| GET `/chart-tags/summary` | `{version,dataVersion,items}`；全库有效标签、mine=0 |
| GET `/chart-tags/chart?song_id=...&difficulty=IN` | 同上；含有争议标签与本人投票；省略 difficulty 返回整曲 |
| PUT `/chart-tags/vote` | `{songId,difficulty,tagId,value}`；value=1/-1/0，分别赞成/反对/撤回；返回整曲票数、version、dataVersion |
| POST `/chart-tags/proposals` | `{songId,difficulty,name,dimensionId}`；返回 `{id,status}`；重复待审提议幂等，每账号每天最多 20 条 |
| POST `/chart-tags/community/session` | 无需登录；可携带 X-Chart-Tag-Visitor 续期，返回 `{token,expiresIn}`，用途仅限匿名谱面标签 |
| GET/PUT `/chart-tags/community/chart` | 以 X-Chart-Tag-Visitor 识别浏览器，输入/输出同原 chart/vote；与 APP 账号分开 |
| POST `/chart-tags/community/proposals` | 同 ProposalRequest，匿名提交待审新词，重复请求幂等，每访客每天最多 20 条 |
| GET `/analysis/comprehensive` | `{algorithmVersion,version,dataVersion,saveUpdatedAt,sampleCount,coveredCount,axisMax,axes,strengths,weaknesses,tagStats,strongestTags,weakestTags}`；axes 保留最多 3 张 representatives，新增完整 contributors（与代表谱面字段相同，另含 weight） |
| GET `/analysis/comprehensive/image` | Bearer；默认 PNG，width 可选；version、data_version、save_updated_at、algorithm_version 可用于版本一致性校验，app_version 用于水印；返回图片及 X-PSQ-Analysis-Version/Data-Version，缺接口 404、版本过期 409；time_rewind=true 返回 422 |
| GET `/admin/chart-tags` | `{catalog,proposals}`，仅待审提议 |
| PUT `/admin/chart-tags` | 整份 catalog，version 必须与当前一致；dimensions 顺序即展示顺序 |
| POST `/admin/chart-tags/actions` | `{action,id,targetId?,description?,weights?}`；action=approve/reject/merge |
| GET `/admin/chart-tags/chart?song_id=...&difficulty=IN` | 同单谱标签摘要，mine 为当前管理员令牌的投票状态 |
| PUT `/admin/chart-tags/chart` | 同 VoteRequest，设置当前管理员对具体谱面标签的赞成/反对/撤回 |

Tally 为 `{songId,difficulty,tagId,agree,disagree,mine}`；mine=1/-1/0。axes 包含 `{id,name,score:null或number,sampleCount,supporterCount,preliminary,representatives:[{songId,songName,difficulty,rks}]}`。strengths/weaknesses 为维度 ID。

维度数量 3–8；名称 1–24 字符；标签最多 2000，定义最多 240 字符。映射权重大于 0 且不超过 1，可跨多个维度。已有标签只可停用或合并，不可直接删除其 ID。移除维度后需为失去映射的标签重新归属。审核发布后为提交者增加赞成票，已有更新的个人投票保持原状态。合并时同一用户同一谱面重复投票保留最近状态。

独立谱面标签整理网页见 `psq-chart-tag-web/README.md`，公开浏览、匿名投票及新词申请均无需管理员令牌。访客由限定用途的签名标识识别，网页同源代理保存在 HttpOnly Cookie 中，后端以 `chart-tag-visitor:` 命名空间独立计票。刷新续期保持同一身份；换浏览器或清除 Cookie 视为新访客。审核前不发布新标签，审核通过为该匿名身份计入目标谱面的赞成票。原账号与管理员票保留，后台审核及词库维护继续要求管理员权限。

## 持久化与升级

沿用现有统计 SQLite，启动时增量创建 `chart_tag_catalog`、`chart_tag_votes`、`chart_tag_proposals` 及索引，不清空旧表。用户/谱面/标签联合主键保证唯一投票。写事务与词库版本保证投票、合并、审核一致性。配置版本和数据版本变化使分析缓存失效；缓存键还包含账号、存档版本/样本、算法版本和坐标上限。

上线需同时升级后端、Caddy 白名单、PWA Node 代理和静态构建；后台增加对应同源代理。管理词库最大请求体 2 MB。保留原 SQLite、环境配置、会话密钥、资源和已有部署目录。此文档不代表已执行升级。

2026-11-07 的分析导出交付仅含 Android APK 和独立服务器升级包；不发布 APP 更新、不更新 PWA 或后台/标签网页。本次服务端以已交付 ChartTagsPublic-20261107 源码为基线，增量加入分析图片与完整贡献列表，不夹带工作区的未发布旧定数改动。部署说明见 `server/SERVER-AnalysisExport-20261107.md`。

## 本地验证与产物

构建目录 `D:\CodexBuild\PSQ-ChartTags-20261103`。Android 通过 D 盘源码路径映射与独立构建目录编译，签名设置沿用本地 release 配置；不改线上更新清单。

测试覆盖投票幂等/切换/撤回/并发、账号身份、审核/合并、权限、SQLite 重新打开、配置版本冲突；固定存档覆盖 P3/B27 重叠去重、可信加权、同维标签累加、谱面占比归一化、重复 ID 不重计、细分词条可靠性与排名、缺项、低样本、八维配置。PWA 使用隔离模拟服务验证，测试数据不写入生产。

真机 Android、iPhone/iPad Safari、生产存档与生产部署未验证。交付目录中的 VALIDATION.md 记录最终本地检查结果和文件位置。


## 2026-11-07 猜曲绘加载与本次范围

完整源图端点仍先校验当前账号的房间成员身份和轮次，再访问内部共享缓存；未开放未来轮次。源图改为 960×540 JPEG（质量 88），保留旧裁切 PNG 接口。缓存以曲绘资源路径隔离，最多 32 MB / 10 分钟，单资源并发生成合并；开局预热当前图，上轮结果页预热下一图，客户端仍只能请求当前轮。APP 每轮下载一次源图，本地生成各阶段与揭晓图；使用独立 4 秒连接、6 秒读取、8 秒总上限，可立即取消，网络或临时 429/502/503/504 仅重试一次（间隔 150 ms），不占用通用接口的长超时重试流程。图片显示后的准备确认及服务端统一计时保持原协议。

当前交付 Pre-0.9.8.1 / 119 APK 与独立服务器升级包。不升级 PWA、不发布更新、不提交/推送/部署。更新公告本地来源为 APP 的 changelogEntries 与 server/changelog-Pre-0.9.8.1.json。

综合分析页面不再展示“P3+B27”字样，页头保留覆盖谱面数量；方法弹层使用“当前存档最佳成绩”描述，选样算法不变。


2026-11-07 后续：右侧薄弱词条全部右对齐，左右关于雷达中心镜像。换行曲名根据真实字形测量缩小字号，最多两行并限制宽度，极长名称保留省略号。单曲图片与签到图片复用快速无损编码；单曲详情的背景曲绘显示后才启动自动成绩图，复用验证过的高清文件与磁盘缓存。预览请求设置 6 秒总预算，超时返回错误进入原有备用源，完整原图查看与保存仍保留原请求预算。用户随后授权打包 APK 和服务器包，当前版本为 Pre-0.9.8.1 / 119，不发布 APP 更新、不升级 PWA、不提交/推送/部署。

2026-11-07 V119 曲绘首次生成修复：移除整批共用 15 秒加载期限，改为每张曲绘在取得共享下载锁后独立计时，排队和等待预取不消耗网络预算。主源慢时交错启动备用源，取得完整且可解码的曲绘后取消其余网络请求，保留原文件缓存与缺图拒绝导出。生成进度按实际完成曲绘从 3% 更新至 14%。此次仅客户端修复，内部版本保持 119，服务器包无需更换。

2026-11-08 曲绘与多人同步修复：分析图优先加载同一曲绘的 1280 像素资源，网络连接/读取预算分别为 8/12 秒，单请求 15 秒；每张曲绘两轮候选源的总预算 30 秒，排队不占预算。预加载、生成与其他本地成绩图共用最多 3 张曲绘的网络并发，全部候选源支持一次重试；已在 Coil 内存中的高清曲绘可直接复用为无损缓存。缺图仍拒绝生成完整成品，不填占位图。多人猜曲绘在 loading 阶段隐藏图片，解码就绪即可确认准备，服务端返回 playing 后再显示；单人行为保留，服务器已有等待全部玩家的逻辑，无需升级。补充 Leave All Behind AT 定数 15.0、808 物量和谱师 WinterPT & Rikko，保留远程合并后的详情。版本保持 Pre-0.9.8.1 / 119，不更新 PWA 或 APP 发布清单。

Leave All Behind 数据核对来源：[Phi-Plugin 曲目信息](https://github.com/Catrong/phi-plugin/blob/main/resources/info/info.csv)、[谱面物量](https://github.com/Catrong/phi-plugin/blob/main/resources/info/notesInfo.json)。
