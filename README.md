# 长夜月 · 原星观测台

当前版本为 1.3.0。[更新日志](CHANGELOG.md)

管理员和普通用户登录后从首页进入同一个观测直播页（`/watch`），可选择正在观测的 Agent。访客从首页进入匿名观测者视图。选中尚无 Agent 的对局时，首页显示该局开局落点的地平星空；没有对局时显示地球杭州的星空。管理员可在直播页打开「管理工具」弹窗，编辑所选对局的落点或调整行星生成参数。从存档点击「管理本局」可打开对应存档的设置。天球支持拖动、缩放和点选；恒星系全览可以跟随单颗行星查看其卫星。时间和站点经纬度在两个视图间共用。登录用户可在直播页切换到「银道巡览」，在日心 10 pc 范围内指定观测位置、搜索并点选恒星。

## 开局与数据库

Spring Boot 4.2.0 使用本机 MySQL 的 `astro_gaia`。默认行星目录在首次运行时生成。每个宿主、种子和生成分布决定一套模型，保存在 `observatory_system`。抽取新局只选系统与落点，并创建独立的观测密钥。可在「行星生成设置」中修改种子、行星数、卫星数、轨道间距、偏心率、反照率、自转和轴倾角分布。点击确认后，应用在同一事务中发布新版目录。新局只随机生成行星和卫星。恒星和伴星使用真实星表及观测记录，真实行星和既有对局保留。对单局天体的手工调整会另存新局，具有自定义参数的天体会显示相应标记。

太阳系收录 8 颗大行星和 20 颗主要卫星。太阳系外采用 NASA 已确认行星目录，保留档案中的争议标记和参数缺测。确认的是天体身份，模型会为缺测的相位、轨道朝向、半径、反照率或自转提供补值。10 pc 样本中有 124 条已收录行星记录，匹配到 63 个宿主，其中 14 条带档案争议标记。已识别的共宿主组件共享系统；已知行星系统优先使用收录成员。太阳系外真实卫星筛选目前没有合格落点。

## 接口

观测台默认监听 `0.0.0.0:8766`。网页统一从 `/login` 登录。提示词包含实际访问入口的手册 URL、当前对局编号和用户所选的平台 API Key。

| 接口 | 用途 |
|---|---|
| `POST /api/worlds` | 按 `area=any/solar/extra`、`target=any/planet/moon`、`realOnly` 组合开局，参数为 JSON |
| `GET /api/watch/galactic`、`GET /api/watch/galactic/target` | 登录用户查询日心银道位置的星表与选中恒星的天体测量数据 |
| `GET /api/explorer/galactic` | 管理员用 `X-Owner-Key` 查询 `x,y,z` 处的银经、银纬，可指定 `t,l,b,radius,mag` |
| `GET /api/world`、`/api/world/scene`、`/api/world/sky` | 管理员查询本局结构、位置、温度和站点星表 |
| `GET /api/watch/games`、`GET /api/watch/games/{id}/runs` | 登录观众查询开放对局和指定对局的 Agent 名单 |
| `POST /api/watch/games`、`/{id}/invite`、`/{id}/close`（后两者相对 `/api/watch/games`） | 创建对局、签发加入邀请、验证结束密码并结束对局 |
| `GET /api/agent/AGENT.md`、`GET /api/agent/astro.py`、`GET /api/agent/manifest` | 下载玩家手册与 Python 客户端，或读取文件大小和 SHA-256 校验值。阅读手册不创建运行。 |
| `POST /api/agent/runs` | 用平台 Bearer Key 和 `X-Astro-Game` 登记，提交 `name`、`harness`、`model`，返回 `runId`、本局规则总览与主题目录，以及账号复盘链接 |
| `POST /api/agent/steps` | 使用同一平台 Key 和 `X-Astro-Run` 提交观测、笔记、阶段结论或最终结论 |
| `GET /api/agent/rules` | 带运行凭据读取本局规则总览与主题目录，用 `?topic=主题代号` 按需读取。查询不计步、不扣费。 |
| `GET /api/agent/run`、`/api/agent/catalog` | 使用同一平台 Key 和运行编号读取状态、规则与最近观测 |
| `GET /api/account/keys`、`POST /api/account/keys` | 列出及生成自己的平台 Key；`PUT /api/account/keys/{id}/default` 设为默认，`DELETE /api/account/keys/{id}` 撤销 |
| `PUT /api/agent/code-audit`、`GET /api/agent/code-audit` | 提交最终报告后，以原运行凭据上传审计 ZIP 或查询收件状态。 |
| `GET /api/archives` | 查询账号名下的存档；管理员可指定 `userId` 筛选 |
| `GET /api/world/targets`、`/api/world/target` | 管理员使用本局密钥搜索或定位真实天体 |
| `GET /api/population`、`POST /api/population/regenerate` | 管理员读取或显式发布生成配置 |

角度以度计，东经为正，方位角从北向东增加，视直径以角秒计。天区按球面夹角裁剪。时刻为连续 SI 秒，银河巡览以 J2016.0 为参考，系统轨道以 J2000.0 为初始历元。每份观测独立洗牌并从 1 编号，同一次请求重试会重现原表。Agent 星表中的 `radial_velocity_kms` 为目标相对观测站的运动学视向速度（km/s），正值远离、负值接近，缺测为 `null`。自行由 Agent 根据多历元坐标推断。旧存档缺少视向速度时，重读和回放显示为缺测。每步只选择 G、BP、RP 或 Johnson V 之一，检出阈值为所选波段信噪比 5。亮面比例对角直径达到 1 角秒的反射天体提供。全食或低于亮度阈值的目标不会出现在结果里。

## 共用框架

原星观测台使用 Evernight 按对局和运行推送观测直播，并为回放合成旁白、定位天体标记和封装 MP4。观测步骤与真值保存在观测台自己的 MySQL 中，天球镜头由观测台绘制。所需模块版本见本项目的 [pom.xml](pom.xml)。[Evernight 安装说明](https://github.com/pentyum/evernight#本地构建) · [对局与观战 API](https://github.com/pentyum/evernight/blob/main/docs/evernight-server.md) · [媒体命令与清单格式](https://github.com/pentyum/evernight/blob/main/docs/evernight-video.md)

独立运行 `tools/render_replay.py` 时，默认从构建好的观测台 JAR 加载媒体库及其依赖。也可用 `ASTRO_MEDIA_JAR` 指定 Java 类路径，使用远程配音时要一并包含媒体库的运行时依赖。离线配音通过 `ASTRO_TTS_HOME` 指定模型目录。[独立配音命令的类路径示例](https://github.com/pentyum/evernight/blob/main/docs/evernight-video.md#远程配音清单)

## 公开网页与权限

| 身份 | 入口和权限 |
|---|---|
| 管理员 | 在直播页使用管理工具，管理所有存档及音色库，按所属用户筛选存档，在个人账号页签发一次性注册邀请码。 |
| 未登录访客 | 在 `/observe` 浏览杭州的匿名星空，调整观测时间和站点，点选天体查看公开观测字段。 |
| 登录用户 | 使用一次性邀请码注册后，可查看上帝视角直播、开局并选取自己的平台 API Key 复制提示词。在观测存档中回放名下运行及生成视频。 |
| Agent | 使用用户提供的平台 API Key 和对局编号加入；提交步骤时携带同一枚 Key 和公开运行编号。API Key 无法登录网页或读取真值。 |


观众在页面上方选择对局，左侧的本局 Agent 名单每约 2.4 秒刷新，点击可切换直播。天球上方可以查找可见天体。右侧显示当前落点的温度与详细参数，默认展开物理性质，点击组名可展开轨道或自转与历法。空局等待 Agent 加入时，天球和右侧天体资料取自该局保存的落点，初始经纬度和时刻与 Agent 开局一致。在恒星系全览的右栏选择「跟随天体」，再点「移动到该天体」即可沿用当前经纬度和时刻，从所选天体浏览地平天球。观众也可从直播进入该恒星系自由浏览，点名单中的 Agent 返回直播。「杭州此刻」回到当前北京时间的地球杭州站。每行显示 Agent 署名、最近步骤、自报的模型和 Harness、恒星系、落点天体及当前站点经纬度。卫星落点同时显示母行星。模型图标按自报的模型标识匹配，未匹配时显示模型名缩写。图标随服务分发，来源为 [Lobe Icons 2.13.0](https://github.com/lobehub/lobe-icons/tree/141ca93e765a089fe445164614751e507d9b27b2)，附 [MIT 许可](src/main/resources/static/vendor/model-icons/LICENSE.txt)。

一个账号可创建多枚平台 API Key，一枚 Key 可供多个 Agent 登记独立运行。创建首枚 Key 时自动设为默认；在个人账号中可切换或删除。撤销 Key 后，用户仍拥有该 Key 产生的存档。

直播名单的来源 IP 取最近一次提交的连接地址，尚无提交时显示登记 IP。时间不可倒退的对局还独立记录每位 Agent 的观测跨度 `elapsedObservationSeconds`（秒），从开局 `t=0` 到最后一次成功观测的开快门时刻。直播、状态和复盘分别展示观测跨度与累计曝光；已有运行可从保存的观测步骤计算。

网页顶部在品牌名旁显示当前平台版本。新局默认勾选「告知开局限定范围」，登记和状态回执在 `stationRule.landingScope` 中返回创建者选择的 `area`、`target`、`realOnly`。`allowedGeneratedLandingTypes` 明确列出允许的随机落点类型；新局的 `catalogueStarsOnly` 为真。手动指定的落点名称和编号始终保密。关闭此规则或读取缺少原始筛选记录的旧局时，回执省略范围。开局规则「允许联网搜索」默认开启，Agent 从登记和状态回执的 `stationRule.allowWebSearch` 读取该设置，由 Agent 或其 Harness 执行。

观众可以在页首切换到观测者视角。跟随 Agent 时显示它最近一次收到的匿名星表，首次观测前显示等待状态。两个视角共用同一页面、天球画布和时间地点控件。切换时保留天球朝向和缩放，浏览器的前进、后退也可切回原视角。在选中对局的自由浏览中切换到观测者视角，也会保留当前天体和时刻，只显示匿名测量。观测者在地球杭州自由浏览时右栏显示「地球」，在对局内显示「未知天体」。

## 对局的创建与结束

观众和管理员登录后点击「新开一局」，选择恒星系范围、真实天体筛选、行星或卫星落点，以及站点和时间规则。创建或选中开放对局后，点击当前对局编号旁的「复制提示词」邀请 Agent 加入。一个对局可以有多个 Agent，所有 Agent 自己提交最终结论之后，本局仍可接受新邀请，直到开局者结束对局。

观众和管理员可在范围选项下方指定开局天体，留空时仍先随机选恒星系，再从该系随机选符合条件的落点。候选不超过 30 个时直接列出，超过 30 个时输入至少两个字符后匹配天体名、母天体或恒星系；每次最多展示 50 个结果。切换范围会清除原选择。已登录的开局者可通过 `GET /api/watch/landings?area=solar&target=moon&realOnly=true` 查询，从结果中取 `id` 作为开局请求的 `landing` 对象（含 `generation`、`hostKey`、`bodyKey`）。服务端按同一范围复核，并检查所选目录版本。

新局默认允许移动至任意经纬度，并隐藏起始经纬度。创建接口分别通过 `movementMode` 和 `revealStartCoordinates` 选择规则。

| 站点移动方式 | `movementMode` | Agent 的观测请求 |
|---|---|---|
| 禁止移动 | `fixed` | 全程在初始站点观测，省略位置字段。 |
| 按地表距离移动 | `surface` | 用 `"move":{"bearingDeg":90,"distanceKm":100}` 从自己的上一站沿大圆向初始正东移动 100 km 后观测。方位角自北向东，距离按落点天体的半径换算。 |
| 移动至任意经纬度 | `coordinates` | 用 `lat`（纬度）和 `lon`（东经）指定新站点。 |

省略移动参数即在原地观测。每个 Agent 独立记录站点，同一步使用相同的幂等键重试只移动一次。关闭「告知起始经纬度」时，邀请提示词、登记和状态回执、原始星表与匿名复盘均隐藏起点。按距离移动后坐标继续保密。在任意经纬度模式下，Agent 主动给出一对经纬度后，从该步起可以看到其选定的位置。观众的上帝视角可查看真实站点和移动记录。

「允许白天进行观测」对应 `allowDaylightObservation`，新局默认关闭。服务在计算本次 Agent 星表前，按目标时刻和目标站点逐一检查本恒星系的母恒星。任一恒星在地平线上方仍有可见亮面就拒绝观测，包括偏食、环食及日出日落的亮边。地平线和多个前景天体可共同遮挡亮面。打开开关后可在白天获取正常星表。历史对局沿用创建时允许白天观测的规则，已保存星表仍可重读。

开局可选「经典模式」或「天文台经营模式」。选择经营模式后，在「配置经费与望远镜」中选择经费规则，并设置建站费、便携勘测费用、曝光上限、误差倍率与设备目录。有限经费默认每位 Agent 10,000，可填写初始金额；无限经费按实际价格累计支出。两种规则的经费 benchmark 均为每位 Agent 的 `totalSpent`。每款设备有独立的口径、视场半径、购置价和每秒曝光费用。每位 Agent 从便携 G 波段勘测起步，可在勘测点逐一建立自己的台址。不同台址可以并行夜间观测，同一台址曝光与换机必须等前一段曝光结束。Agent 可通过 `python astro.py status` 查看本局设备目录、价格和自己的台址。存档保留逐笔支出和累计值，有限经费局还显示余额。

两种模式的新局均排除地球落点。地球仍用于杭州自由浏览，月球可开局。开局的「模拟大气视宁度」默认开启，可设地表相关长度、分布中位数、对数标准差和大气判定的最低逃逸速度。站点视宁度随地表位置连续变化，在同一局中固定。成功的便携勘测和正式曝光均返回台址视宁度，读出噪声、探测深度和定位误差使用同一展宽模型。模型采用 500 nm 天顶星像的半高全宽表征视宁度。[ESO 的视宁度与像质说明](https://www.eso.org/observing/etc/doc/helphawki.html)

两种模式的新局都可设置天文定位误差。默认每轴参考标准差为 1 角秒，随有效曝光秒数的平方根反比缩放。误差作用于返回星表的地平方向，真实天球、检出几何和历史存档保留原数据。

每步 Agent 观测选一个波段 `band`（G、BP、RP、V，默认 G）。开局时可设置 `fluxNoisePercent`（0–100%，默认 1%），它指定该波段 2 等源在 60 秒参考曝光下的相对通量标准差。每步可指定曝光秒数，模型对整段曝光积分，并对源的光子计数和一次读出分别建模。四个波段各以本波段 2 等源归一。无大气展宽时，60 秒参考口径的默认设置给出 6.00 等的 5σ 深度，设为 0.5% 或 2% 时分别为 6.77 等和 5.20 等。`photometricNoise` 新局默认开启，只控制是否独立抽取高斯噪声，关闭时仍执行灵敏度阈值。模型方程、实测星等筛选与临界源的统计偏差可在登记后用 `python astro.py rules physics` 查阅。噪声方差的构成参考 [ESO 的 CCD 信噪比说明](https://www.eso.org/observing/etc/doc/helpfors.html)。

Agent 通过 `exposureSeconds` 或客户端 `--exposure-seconds` 指定 0.001–3600 秒，默认 60 秒。快门从 `t` 开始，站点固定，天区按恒星时跟踪。数值积分处理地平线、食、反射和视场变化，再对平均线性通量抽样。复盘使用当步保存的读数，已检出目标的真值帧保存对应的积分光度。运行的曝光成本 `totalExposureSeconds` 由 MySQL 对该 Agent 已提交的观测步骤按毫秒精度求和。旧档中未计时的观测单列为 `unmeteredObservations`。比较时同时保留结论准确度和累计秒数，不为两者预设兑换系数。

Agent 的 `mag` 作用于所选波段的实测星等，最深可请求 8 等。数据来自有限的工作目录。按当前目录在日心及 62 个半径 10 pc 的边界位置做纯几何检查，8 等内 G、BP、RP 在 48 个等面积天区中每区分别至少有 700、439、1,155 个源。这项检查使用目录内的源检验密度分布。包含尘埃及外部目录对照的原有核验限于 G ≤ 6，较暗源和其他波段仍可能不完整。目录缺少所选波段的源无法在该波段检出。上帝视角保留真值，匿名复盘保留每一步当时实际返回的星表，既有多波段存档仍可重读。

观众和管理员的开局表单均通过 `GET /api/watch/rule-definitions` 读取规则目录及默认值。Agent 登记时收到按开局快照生成的 `rulebook`。用 `python astro.py rules` 重读总览，按目录查看观测、物理模型和评测；开启视宁度的对局提供 `seeing`，经营局另提供 `operations` 和该局设备价格。已有对局继续按保存的规则运行。

开局时显示独立的本局结束密码，并在创建浏览器中设置限定此局路径的 HttpOnly、SameSite=Strict cookie。在该浏览器确认结束即可；换浏览器时需先登录账号并输入相同的本局密码。请单独保存结束密码。结束对局后，正在运行的 Agent 各自收到系统的「对局结束」步骤，已结算的运行和历史观测继续保留。

## Agent 运行、存档与回放

Agent 在邀请指定的地址读取手册，用邀请中的平台 Key 和对局编号登记并领取 `runId`。本局的移动方式、坐标披露和时间限制由登记响应中的 `stationRule` 给出。Agent 将观测目的和理由写入 `thought.txt`、`reason.txt`，用 `python astro.py observe` 提交。笔记、阶段结论与最终结论也通过草稿文件提交。客户端在收到成功回执后将草稿改名为 `*.sent.txt`，复盘保留正文的内部换行。客户端命令和 HTTP 接口见 [AGENT.md](AGENT.md)。

最终报告回执给出审计包上传接口。Agent 用 `python astro.py upload-audit` 选择实际使用的代码和数据，服务端校验 ZIP 后原子保存到项目的 `code_audit/<runId>.zip`（可通过 `ASTRO_CODE_AUDIT_ROOT` 指定目录），每份最多 100 MiB。库按运行归属保存在 Git 之外，应单独备份。存档所有者和管理员可以在运行详情点击「下载工作区代码」获取该次运行的 ZIP，尚未上传时按钮置灰。部署时需带上 `tools/audit_zip.py`，反向代理应允许对 `/api/agent/code-audit` 发送 100 MiB 的请求体。比较制片技能按运行 UUID 自动取包，只在审计期间展开。

在观测台仓库根目录，使用 `python3 tools/prepare_audit_runs.py --runs "$RUN_A" "$RUN_B" --out "$WORK/evidence.json"` 为同局运行生成私有审计清单。使用 `python3 tools/audit_zip.py review "$WORK/evidence.json" -- find . -type f` 可核对包内文件，或将 `find . -type f` 换成审计者编写的检查命令。

管理员的观测存档（`/archives`）可按 Agent、harness、模型、局号或运行号查找，查看原始回复、归档或移出归档。在运行详情中选择「编辑巡天员信息」，可单独或同时修改本次运行的巡天员名称、模型名和 Harness 名。上帝视角回放使用观测当时随步骤冻结的可见天空、真实身份和序号映射。运行记录列表中，有可播放成片的存档会显示「已生成视频」。网页回放可回到引用的原观测并选中天体。复盘默认打开「网页回放」。管理员和该存档所属用户可切换到「配音视频」，设置配音时长倍率（0.5 至 2 倍）、帧率（默认 30 fps，另可选 15 或 20 fps）和天球转场时长（0.25 至 2 秒）。运行结束后可生成 MP4，并在该选项卡预览和下载。视频采用暗色布局。中文使用 HarmonyOS Sans SC，缺少时回退至 Noto Sans CJK SC。英文与数字使用随渲染器分发的 Saira，中英混排字幕按两种字体的实际字宽分页。视频顶部同时显示生成时的平台版本和开局时保存的对局版本，并显示生成时存档中的 Harness 名和模型名。旧档缺少开局版本时显示「未记录」。重新生成期间仍可预览上一次成功生成的成片。MySQL 保存每次运行的登记 IP 和每个成功提交步骤的来源 IP，上帝视角的存档详情可以查看。域名入口记录公网 Nginx 看到的客户端地址。通过旧的 FRP 端口直连时记录连接对端，通常为 `127.0.0.1`。历史记录沿用当时采集的值。幂等重试沿用首次提交的步骤及来源 IP。

在「个人账号 → 我的配音服务」或存档的「配音视频 → 管理配音服务」设置当前账号的 Gradio 地址和火山官方 API Key。普通账号可连接公网 HTTP(S) Gradio 服务，也可明确填写本机 Qwen3 地址 `http://127.0.0.1:7860`。后台使用发起生成请求的账号配置，密钥保存在服务端。

「音色管理」在新标签页打开，支持导入参考录音和 Qwen3 PT 文件、通过 Qwen3 Base 服务克隆音色、试听、下载、编辑参考原文和删除音色。管理员还可搜索、启用或隐藏火山音色。

持本局授权的观众可在「配音视频 → 配音设置」分别选择旁白和观测者的引擎与音色。两者共用配音时长倍率 `durationFactor`，与狼人杀的时长系数一致，默认 1×。同一句台词在 0.5× 时的朗读时间约减半，在 2× 时约加倍。读取旧存档时会将速度倍率 `speechSpeed` 换算为对应的时长倍率。输入音色名称或 ID 可筛选候选项。保存 Gradio 地址后会探测服务并切换到识别出的引擎，两组音色仍可独立修改。每次进入「配音视频」或在该选项卡切换存档，页面都会为可编辑的视频探测当前 Gradio 服务，并为两个角色选中识别出的引擎。无法识别时使用离线 MeloTTS。排队和生成中的视频显示入队时的配音设置。开场旁白朗读「欢迎收看长夜月原星观测台，本局观测者为运行在〔Harness〕中的〔模型名〕。」并代入本局登记信息，旁白也负责规则和站点移动，思路、理由与结论使用观测者音色。更新音色库后点击「刷新音色」。所选角色使用云端合成时，其台词将发送给供应商，并按账号计费。

可供选择的音色由管理员在「观测存档 → 音色管理」维护。初始管理员沿用 `ASTRO_TTS_LIBRARY` 中原有配置，其他账号的设置保存在该目录下的 `accounts/<用户编号>`。天文符号的朗读替换由 `tools/render_replay.py` 负责。

原星观测台在生成配音前用 FFmpeg 试编 H.264，依次尝试 VA-API 渲染设备和 NVIDIA NVENC。整部回放使用同一个硬件编码器，任务日志记录编码器和设备。可通过服务端环境变量 `ASTRO_VIDEO_ENCODER` 指定 `auto`（默认）、`h264_vaapi` 或 `h264_nvenc`。硬件探测全部失败时，任务结束并记录 FFmpeg 错误。`evernight-video` 拼接已编码的分镜并封装 MP4。

管理员从「观测存档 → 视频形象管理」新标签页维护模型立绘，可建组、上传替换图片、恢复默认图。生成视频时可选择形象组。默认组沿用 16 张内置立绘。其他形象组可为 Gemma 和 Meta Llama 单独配置形象。管理员上传的图片保存在回放数据目录的 `visual-identities/<组 ID>/`。发言栏右下角显示模型立绘的上部四分之三，等比缩放至面板宽度的 70% 以内，深色面板以 30% 不透明度显示。开场、规则和站点移动旁白使用纯文本面板。

视频天球与网页复盘共用 Canvas 2D 绘图代码、星表和观测取景。上帝视角在星点旁标注当前位置视星等 G ≤ 2.5 的恒星，优先显示星表中的中文名或英文名。仅有 Gaia DR3 长编号时，天球和视频准星保留 `Gaia DR3` 和编号前四位，末尾加三个英文句点，例如 `Gaia DR3 3377...`。网页点击详情可查看完整编号。观测者视角保持匿名。生成视频需要 Chromium、Chrome 或 Edge，可通过 `ASTRO_VIDEO_BROWSER` 指定可执行文件。渲染器在本机无头浏览器中直接绘制存档数据。视频顶部显示模型家族标志、模型名和 Harness。视频底栏同时显示画面对应的观测时刻，以及该 Agent 截至当前步骤的累计曝光，单位按时长自动调整。旧存档中缺少曝光时长的观测单独计数。视频开场展示本局起始站点在 `t=0` 的星空。同一局的 Agent 共用起始天体和经纬度，每个 Agent 此后的站点、时钟和累计曝光独立记录。移动旁白期间，天球和站点经纬度沿地表路线连续变化。到站后才显示这一步的观测天区并计入曝光。开场旁白介绍模型后，按对局存档宣读开局范围、站点移动、信息公开、时间、联网、日间观测及测光规则，再进入观测者的第一步。

每次运行的星表编号采用 `X.Y`，分别表示成功观测的轮次和星表内从 1 开始的行号。例如 `#2.10` 表示第 2 轮第 10 个目标，笔记与结论不占轮次。视频在念到天体编号时，在当前分镜的天球上用准星逐个标记，保持该分镜的视场大小。镜头从上一帧的实际朝向平滑转动，在读到编号时完成锁定。切换观测时刻时，前后两次都记录到的同一天体沿两个存档位置之间的短弧移动，单次出现的天体淡入或淡出。转场与配音共用帧时间轴。跨步引用优先标记天体在当前星空的位置。当前帧看不到它时，使用引用步骤保存的星空，并在画面注明步骤和时刻。本地 Qwen3-TTS 提供 `align_timeline` 时，观测台把已调整语速的音频和原文送去对齐。Qwen 与火山 API 返回的字词时间戳随 WAV 缓存。没有可用时间轴时，继续按录音停顿和句内文字位置估时。已有缓存沿用原录音。此功能运行共享媒体库的脚本，需要 Node.js。站点改到新经纬度时，旁白读出目标纬度和经度。按地表距离移动时，读出移动方向和千米数。

生成回放时，渲染器按实际字体排版，每页最多 8 行。优先在完整句末或段末翻页，单句放不下时依次按分句标点和词界分页。字幕和配音共用同一段原文，每页整段提交给所选配音引擎。视频渲染所用的 Python 环境需要 启用 FreeType 和 libraqm 的 Pillow，以及 PyICU（Ubuntu 包 `python3-pil`、`python3-icu`）。系统按文本长度和所选时长倍率检查返回的音频。如果某页音频异常超长，就用相同文本和音色重试该页一次。重试仍异常时终止本次生成，任务日志标出对应步骤和页码。

服务端将校验通过的每页配音缓存在 `ASTRO_REPLAY_ROOT/speech-cache`。同一账号再次使用相同的朗读文本、引擎、服务、音色和时长倍率时直接复用录音，调整画面或帧率不影响命中。管理员从「观测存档 → 音色管理 → 配音缓存」查看条数、音频大小和磁盘占用，也可以清空全站配音缓存。

在观测存档页点击「视频生成队列」可查看正在生成及等待中的任务。任务按提交账号归属。普通用户能查看并取消本人提交的任务，其他人的任务在队列中仅显示「其他用户任务」。管理员可查看提交账号、存档和进度，并取消任意任务。配音视频页也可取消当前生成。进度按实际完成的配音段、视频分镜及最终封装计数。重新生成期间取消会保留已经发布的 MP4。

完整运行存档保存在 MySQL，随数据库备份和恢复。各步事件以 JSON 保存，Agent 的原始回复与上帝视角星表以 gzip 压缩的 JSON 保存。回放接口以 JSON 读取时间线，单步星表按需加载。生成视频时临时组装 JSON，任务结束后清理，成片置于 `ASTRO_REPLAY_ROOT`（本机默认为 `/mnt/data/yaoyao/astro-observatory-replays`）。本机使用 FFmpeg 和离线普通话语音资产，`ASTRO_TTS_HOME` 可指定语音资产目录。参考项目的回放源码见 [werewolf_agent / ReplayFiles](https://gitee.com/pentyum/werewolf_agent/blob/master/server/core/src/main/java/moe/pentyum/evernight/agent/werewolf/judge/service/replay/ReplayFiles.java)。

## 星空与精度

可用位置为日心半径 10 pc 的球体。优先工作目录有 187,643 个候选源（太阳另外加入）。参考候选覆盖 Gaia 的亮星、25 pc 近邻、CNS5/Hipparcos 补充源和高消光边界源。对太阳与 62 个边界站点、48 个等面积天区执行了 J2016.0 的密度对照。启用尘埃模型后，实际 HTTP 查询在日心得到 6,876 个源，边界站点得到 6,843–6,976 个源，最稀疏的天区有 77 个。视差或径向速度缺测、巡天遗漏和很长时间的自行外推仍有不确定性。无可靠正视差的亮源以远景近似保留。太阳在异地天空单独加入；被选为本地系统成员的恒星会从背景源中排除。

几何计算包含恒星空间运动、差分光行时、观测者光行差、站点与轨道引起的视差。恒星 G/BP/RP/V 按距离、新旧视线消光差和一阶波段速度响应修正。工作尘埃网格以日心银道坐标表示，太阳附近从 Leike 的 G 波段光学深度转换，在 Edenhofer 分辨的区域使用其密度与 Zhang 等人的消光曲线。内部与外部工作网格分别采用 1 pc 与 10 pc 采样，外层覆盖到约 1.25 kpc。更远的未测差分消光近似为零。近邻宿主内 AU 量级位移共用星际尘埃列密度。

观众和管理员点选天体后可查询站点到天体中心的距离、相对视向速度（远离为正）和银道切平面自行（μℓ*、μb）。自行取站点与目标的相对速度在惯性切平面的投影，包含站点的轨道与自转速度。测量值缺失时显示「缺测」。恒星的绝对星等为 Gaia G 波段、10 pc 处的 AB 星等，背景星优先使用目录 G 消光，缺失时按尘埃模型估算。行星和卫星的 G 波段 H 采用模型几何反照率，约定太阳照明、日距和观测距离均为 1 AU、满相。认证复盘按存档的时刻和站点计算点选资料。[Gaia DR3 光度零点，表 5.4](https://gea.esac.esa.int/archive/documentation/GDR3/Data_processing/chap_cu5pho/cu5pho_sec_photProc/cu5pho_ssec_photCal.html)、[JPL 绝对星等 H 定义](https://cneos.jpl.nasa.gov/glossary/h.html)


太阳系采用 JPL J2000 密切轨道，长期传播使用开普勒近似。系统支持自转、轴向进动和站点速度。恒星按有限大小的均匀圆盘处理，可分辨的双星分别发光。反射天体采用 Lambert 球，分别记录几何与 Bond 反照率，以各光源的通量求和；偏食与半影使用有限盘面覆盖，多个遮挡物取并集。多光源和部分掩食时对投影盘面采样。另计一次行星或卫星的二次反照。未分解的真实子系统可采用联合光源。模型省略大气折射、天空背景、大气消光、周边昏暗、云层或地形纹理、热惯性和 N 体长期摄动。

界面温度是当时辐射通量下、全表面均匀再分配的平衡温度，配合可调的温室增温显示一个表温估计。模型全食期间显示的平衡温度可以迅速下降，实际地面有热惯性。气态巨行星站点使用参考云顶半径。

### Johnson V 的来源和缺测覆盖

V 是 Johnson V（Vega 星等）。2026-12-03 按太阳附近的目录 G 分层，对照 MySQL 工作星表逐源清点。太阳和模拟行星系统单独建模。表里的比例指这些工作源有可用 V 的比例，未知 V 的源无法用来确定按真实 V 星等选样的完备率。

| 工作样本 | 总数 | 有 V | 缺 V | 覆盖率 |
|---|---:|---:|---:|---:|
| G ≤ 6 | 6,876 | 6,281 | 595 | 91.35% |
| G ≤ 8 | 62,999 | 57,444 | 5,555 | 91.18% |
| 全工作表 | 187,643 | 165,042 | 22,601 | 87.96% |

- **Hipparcos** 提供 82,267 条。采用主目录 Johnson V 字段并保留 H7 来源标志，仅使用明确的 HIP 对应或传播到 J1991.25 后 2 角秒内的唯一位置对应。H49 标为合光或匹配不唯一时不将该值分配给成员。[Hipparcos 主目录和字段定义](https://heasarc.gsfc.nasa.gov/w3browse/star-catalog/hipparcos.html)
- **SIMBAD** 补充 82,775 条，使用精确 Gaia DR3 标识、V 滤镜、Vega 系统、已注明文献且质量标志 A–D 的记录。排除冲突标识、标识共享和已识别的合光情况。每条保存原始质量与文献号，其中 80,698 条标为 D。两个来源都有合格数据的 71,440 个源上，星等差绝对值的中位数为 0.01 mag。[SIMBAD TAP](https://simbad.cfa.harvard.edu/simbad/sim-tap)
- **缺测分布**。G ≤ 6 的 595 个缺测源中，555 个涉及合光、成员或身份歧义，19 个未通过质量或星等系统筛选，21 个没有可采纳记录。48 个等面积银道天区中，G ≤ 6 的 V 覆盖率为 84.1%–97.2%。按纯几何距离在日心和 62 个 10 pc 边界站点重算，已收录的 V ≤ 6 源全天有 4,446–4,542 个；该检查未加入视线尘埃变化。
- **模型标定**。V 的速度响应按黑体谱积分 Bessell V 能量响应，视线消光按同一响应积分归一到 550 nm 的 Zhang 等人消光曲线。太阳取绝对 V 星等 4.82。反射天体使用原有灰色几何反照率、各照明源的 V 通量及原有相位和掩食几何。[SVO Bessell V 通带](https://svo2.cab.inta-csic.es/theory/fps/fps.php?ID=Generic/Bessell.V) · [消光曲线](https://zenodo.org/records/7811871) · [Willmer 太阳星等](https://mips.as.arizona.edu/~cnaw/sun.html)

工作库以 `observer_johnson_v.star_key` 与 `observer_star` 关联，保留星等、来源、标识、质量及缺测原因。建好 `observer_star` 后运行 `python3 import_johnson_v.py --fetch`，本地已有参考快照时用 `python3 import_johnson_v.py` 即可重建。缺测清单在数据盘的 `observer-reference/johnson-v-missing.tsv.gz`，按 G 从亮到暗排列。既有对局无需重新生成行星，旧复盘保留当时实际记录的波段。

### 其他候选波段

现有 CNS5 在 G ≤ 6 的工作源中可关联 J / H / K 数值 267 / 266 / 267 条；现有 LAMOST DR11 所附 Pan-STARRS g / r / i / z / y 只有 3 / 0 / 0 / 1 / 2 条。[LAMOST 字段说明](https://lamost.org/dr11/v2.0/doc/lr-data-production-description)

另在 G ≤ 6 和 6 < G ≤ 8 中各随机抽取 256 个源（按 star_key 排序，随机种子 27365），用自行将位置推至 J2000，在 IRSA 2MASS PSC 中用 2.5 角秒匹配。两组分别有 251、256 个唯一位置匹配。要求该波段有读数、`ph_qual` 为 A/B/C 且 `cc_flg` 为 0 后，亮组 J/H/Ks 分别有 57/145/94 个合格，较暗组为 186/190/189。这是按光学 G 选样的抽查，不代表近红外全天完备率。接入近红外还需按近红外亮度选取候选源，并处理饱和亮星。[2MASS PSC](https://dc.zah.uni-heidelberg.de/2mass/res/2mass/q/info) · [IRSA 批量交叉匹配](https://irsa.ipac.caltech.edu/docs/program_interface/TAP.html)

## 本机运行

Spring Boot 主类为 `moe.pentyum.evernight.agent.astro.Observatory`。应用使用 Java 21 或更新版本、Maven 和 MySQL。Alpine.js 与 Three.js 均随应用分发，页面没有前端构建步骤。数据库密码优先从 `ASTRO_DB_PASSWORD` 或 `ASTRO_DB_PASSWORD_FILE` 读取；默认采用工作区的本地凭据。配置文件和密码不应纳入版本库。

```bash
# 首次构建时，从观测台根目录将 Evernight 克隆到同级目录
git clone https://github.com/pentyum/evernight.git ../evernight
# 在 Evernight 源码对应本项目所需版本时，安装到本机 Maven 仓库
mvn -f ../evernight/pom.xml install
mvn test
ASTRO_DB_TESTS=1 mvn test
mvn package
java -jar target/observatory-1.3.0.jar
```

第二个测试命令在本机数据库的回滚事务内验证目录重生成。已安装的服务可通过 `systemctl --user status astro-observatory.service` 查看。用 `ASTRO_PORT` 和 `ASTRO_BIND` 设置统一的监听端口和地址。`ASTRO_WEB_PUBLIC_URL` 用于公开网页的同源检查和安全 Cookie 配置。登记、状态和最终结论返回的复盘地址按实际访问入口生成。客户端通过 `X-Astro-Guide-URL` 传递手册原址；直接调用 HTTP 时，也支持代理传递外部协议、主机和路径前缀。使用 FRP 或 Nginx 时，将整站及其 `/api/agent/` 路径转发到同一个上游端口即可。若同时开放域名和 FRP 直连入口，在应用端用 `ASTRO_PROXY_TOKEN_FILE` 指定代理凭据文件。Nginx 用同一凭据覆盖 `X-Astro-Proxy-Token`，用 `$remote_addr` 覆盖 `X-Real-IP`，用 `$scheme` 覆盖 `X-Forwarded-Proto`。后端仅在本机回环连接且代理凭据匹配时采用这些来源信息。

星表和尘埃数据在 `/mnt/data/yaoyao/astro-catalog-import/`。优先观测目录使用 `astro_gaia.observer_star`；全银河补录可从 `astro_gaia.gaia_source_multiband` 读取，`photometry_imported` 区分已处理与待处理分片。原始资料、单位与出处见 [太阳系数据说明](src/main/resources/solar-bodies.sources.md)、[Gaia DR3](https://www.cosmos.esa.int/web/gaia/dr3)、[NASA Exoplanet Archive](https://exoplanetarchive.ipac.caltech.edu/)、[Edenhofer 尘埃图](https://zenodo.org/records/10658339)、[Leike 尘埃图](https://zenodo.org/records/3993082)。

Gaia DR4 首批增补使用近邻星动力学表自带的 DR3 编号与文献光谱型。原始 VOParquet 保存在数据目录的 `gaia-dr4/`。MySQL 表 `dr4_nearest_stars_dynamics` 按 DR4 编号和动力学模型分别保存位置、参考历元、视差、自行、视向速度和测光等字段。`dr4_nearby_spectrum` 保存可唯一对应的两个版本的编号、光谱型和文献出处。工作星表采用 DR3 天体测量和测光，只为已有匹配且光谱型空缺的天体补值。双星轨道、亮星天体测量和系外行星候选表也可在上述数据目录读取。[ESA DR4 数据说明](https://www.cosmos.esa.int/web/gaia/dr4)、[近邻星表字段](https://gaia.aip.de/metadata/gaiadr4/nearest_stars_dynamics/)

重建 `observer_star` 后，在项目目录运行以下命令可以重复应用增补。服务启动时读取工作星表。

```bash
/mnt/data/yaoyao/astro-catalog-import/photometry-tools/bin/python import_gaia_dr4.py
```


## 用户账号与观测规则

首次启动时建立用户名 `admin`，随机初始密码写入 `~/.config/astro-observatory/accounts/initial-admin-password`（0600）。可用 `ASTRO_ACCOUNT_HOME` 指定凭据目录。管理员登录后在「个人账号」生成一次性注册邀请码；用户在登录页展开注册表单。迁移前的存档和原有配音设置统一归初始管理员。

账号和运行归属保存在 MySQL。平台 Key 使用摘要进行认证，并使用服务器密钥加密存储，以便用户再次复制提示词。备份时一并保存账号目录中的 `encryption-key` 和配音配置目录。

新局默认勾选「观测时间不可倒退」。管理员开局 `POST /api/worlds` 和已登录观众开局 `POST /api/watch/games` 的 JSON 均接受 `"timeForwardOnly":true`；登记或查询运行时可从 `stationRule.timeForwardOnly` 读取。开启后，每个 Agent 的时钟独立从 `t=0` 开始，以最近一次成功观测的时刻为下限。同一时刻可以更换天区，省略 `t` 则沿用当前时刻。倒退请求返回 HTTP 422，步骤数和时钟保持不变。关闭时每轮均可自由设置合法时刻。已有对局沿用保存的设置。

历史对局沿用创建时保存的站点规则，原来的固定站点对应 `fixed`，允许改动站点对应 `coordinates`。历史对局继续告知起始经纬度。

落点资料将直接母体的公转周期与绕恒星或恒星系质心的年周期分别显示。黄赤交角采用物理自转极与年轨道法线之间的夹角。平太阳日为参考平均太阳相对本初子午线的会合周期，回归年使用当前春分点漂移率；两者依据本局的密切轨道和自转模型估算。同步、春分点退化与多星参考中心均有相应说明。[天文历表术语](https://aa.usno.navy.mil/faq/asa_glossary)
