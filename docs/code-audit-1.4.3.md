# 原星观测台 1.4.3 代码审计

审计日期 2026-12-12 · 基线 `608844c` · 范围为该提交的项目代码及其测试、配置和文档。

## 1.4.4 整改结果

下文“基线结论”起保留审计当时的证据、路径、行号和测试结果。对照已移动的文件可用 `git show 608844c:仓库相对路径`。当前行为见[更新日志](../CHANGELOG.md#1442026-12-12)和[数据库升级与配置说明](../README.md#数据库升级和容量设置)。

- A1–A4 已补充回归测试，覆盖恒星缓存顺序、租入曝光与支出、失败重试和网格缺失。旧观测快照保留原值。
- S1 按产品要求保留邀请内的平台密钥及跨局复用。客户端默认要求 HTTPS，可信本地测试可设置 `ASTRO_ALLOW_HTTP=1`。S2、S3 已限制 IP 可见范围、子进程环境、上传容量与并发。
- C1、C2 和 F1–F3 已调整提交排队、成片发布、累计指标、事件通知、预览并发和回放缓存。升级到结构版本 6 前需备份并停止旧版本写入。
- D1 及模块拆分已落实到运行手册、统一检查入口、数据库初始化、观测计算、历史查询、PvP 租务与账务、回放渲染。按相同的 `jdeps` 统计口径，直接互相依赖的类对从 27 对降至 15 对，最大强连通分量从 29 个类降至 9 个类。观测规则和天体计算内部仍存在循环依赖。

整改后在隔离的 MySQL 8.0.46 上完成新库初始化和版本 5 升级验证。Java 114 项、JavaScript 21 项、Python 客户端 9 项及工具 60 项，共 **204 项通过，0 失败，0 跳过**。另外验证了 Evernight Video 0.2.6 的 13 项测试。一次包含 10,000 步的模拟运行中，MySQL 执行计划显示旧指标查询读取 10,000 行步骤，新指标查询读取 1 行累计数据。此结果只针对累计指标查询。

## 基线结论

**项目有局部严重耦合，值得分阶段重构，现有架构可以保留。** 天体几何、测光、临时文件校验、运行提交和视频渲染都有可复用的实现。维护成本集中在运行日志、房间状态、授权过滤器和跨语言数据约定。已经出现三个直接影响使用的后果，分别是观测值受请求历史影响、新库无法导出审计清单，以及部分失败请求无法在原工作区纠正。

## 先处理什么

下表按影响和可复现性排序。P1 建议在相应功能下一次投入使用前处理，P2 适合近期迭代，P3 适合随相关开发清理。部署条件会改变安全项的优先级。

| 优先级 | 发现 | 证据 | 影响 |
|---|---|---|---|
| P1 | A1 恒星视直径依赖访问顺序 | 实验复现 | 相同输入得到不同物理量，样本内最大约为原值的 3.04 倍 |
| P1 | A2 审计导出与数据库和 PvP 事件不一致 | 新建库实测、独立函数复现 | 新库查询直接失败，修正查询后租入曝光仍无法统计 |
| P1（有条件） | S1 邀请包含可复用的平台密钥，允许 HTTP | 源码确认，部署未知 | 不受信任的 Agent 或明文链路会扩大密钥暴露范围 |
| P2 | A3 客户端 413 后卡住，网页登记缺幂等键 | 模拟回执、真实事务 | 错误草稿无法改正，丢失登记回执后可能重复建档 |
| P2 | C1 Java 21 的曝光排队占住载体线程 | 跨 JDK 对照 | 并发房间进度可能一起延迟 |
| P2 | F1、F2 反复读全历史、长轮询反复查库 | 执行计划、会话计数 | 历史越长，提交和查状态越慢，多用户争用 5 个连接 |
| P2 | F3 预览与回放的资源开销 | 静态分析、循环计数 | 长时间持有连接，回放访问越久占用越多 |
| P2 | C2 视频发布和恢复存在不一致窗口 | 代码路径推演 | 失败或重启时文件内容可能与任务状态不符 |
| P2 | S2、S3 隐私、子进程权限和上传总量 | 代码路径确认 | 非必要的 IP 及环境变量传播，磁盘和进程消耗缺少总量约束 |
| P2 | A4 尘埃网格修复条件不完整 | 模拟缺文件复现 | 脚本执行结束仍缺运行文件 |
| P3 | D1 历史分支、手册和环境约定漂移 | 全库引用和测试核对 | 新开发者容易沿用失效约定 |

## 1. 正确性与数据一致性

### A1 · 同一颗星在缓存预热前后得到不同视直径

[Stars.java L147–156](../src/main/java/moe/pentyum/evernight/agent/astro/Stars.java#L147-L156) 的零点分支直接返回消光差 0，非零位置会写入恒星对象的 `oldColumn`。[Stars.java L181–196](../src/main/java/moe/pentyum/evernight/agent/astro/Stars.java#L181-L196) 在缺少实测 `a0` 时又用这个可变字段或 0 估算消光。对缺少距离的恒星，视直径公式直接用到这个值。[Sky.java L110–119](../src/main/java/moe/pentyum/evernight/agent/astro/Sky.java#L110-L119) 还会将直径传给遮挡计算和返回行。

**复现实验**　在新建的 `Stars` 实例上，取运行时目录中距离非有限、`a0` 非有限且 G ≤ 8 的 162 个源。固定时间为 0，视场全开，不加随机噪声，调用 `Stars.observe`。按日心原点、沿 X 轴 1 pc、日心原点的顺序切换观测点和尘埃原点，速度均为零。两次原点结果按星源编号比对，162 个源的直径全部变化。例子如下。

| Gaia 编号 | G | 第一次原点观测 | 再次原点观测 |
|---|---:|---:|---:|
| 1834348684966184448 | 5.88116 | 0.000425065″ | 0.000895000″ |
| 4170583776109015808 | 5.81473 | 0.000399062″ | 0.001212335″ |

这个差异单线程即可复现。绝对量为毫角秒级，实验没有证明所有天体、所有星等或历史冻结回执都有误。另有独立的线程安全问题，缓存 Map 的同步只保护数组的取得，数组元素的读写仍在锁外。部分 `oldColumn` 读取也绕过了写入时的锁。依据 [Java 内存模型 §17.4.5](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5)，这些访问需要建立可见性保证。

**修复与验收**　先确定缺失 `a0` 时的物理基准，按星源预计算或安全地惰性初始化只读基准。零点和非零点使用同一个基准。缓存可按分块计算后发布只读结果，避免长时间锁住整张星表。用上述顺序、反向顺序、并发交错和缓存淘汰四组用例验证同输入的无噪声结果一致。保留既有记录的原始回执。

### A2 · 跨语言约定已导致导出失败

1. [prepare_audit_runs.py L77–83](../tools/prepare_audit_runs.py#L77-L83) 读取 `m.unmeteredObservations`。新建库的 [JournalSchema.java L105–115](../src/main/java/moe/pentyum/evernight/agent/astro/JournalSchema.java#L105-L115) 只定义了运行编号、累计曝光、观测跨度和总支出四列。按 [README.md L120](../README.md#L120) 的命令选择同一对局的两次测试运行，MySQL 返回 `1054 Unknown column 'm.unmeteredObservations'`。在临时副本中去掉这个过时投影后，两条运行均成功导出。[CHANGELOG.md L38](../CHANGELOG.md#L38) 已记录取消未计时观测计数。
2. [PvpMatch.java L234–236](../src/main/java/moe/pentyum/evernight/agent/astro/PvpMatch.java#L234-L236) 产生 `rented_exposure`，[prepare_audit_runs.py L98–136](../tools/prepare_audit_runs.py#L98-L136) 只为四种活动初始化费用字典。单条租入曝光传入 `business_summary` 即抛 `KeyError`。单纯给字典补键仍会漏掉租入曝光次数，而且出租方余额还需要考虑收入。服务端余额口径见 [PvpMatch.java L389–393](../src/main/java/moe/pentyum/evernight/agent/astro/PvpMatch.java#L389-L393)。

**修复与验收**　去掉废弃列，给导出格式标版本。租入曝光单独计数，台址编号同时带台主，分别记录设备费、支付租金和收到租金，并明确可用额是否扣除预约。用同一套临时库从 Java 写入经典、经营、双人租赁三种记录，再实际运行 Python 导出，逐项核对服务端状态。旧部署视图可能有该列，不能依靠旧库验证新装兼容性。

### A3 · 命令行和网页的重试语义不一致

- [AgentRunApi.java L27–40](../src/main/java/moe/pentyum/evernight/agent/astro/AgentRunApi.java#L27-L40) 在业务提交前拒绝超过 128 KiB 的 JSON。[astro.py L248–260](../client/astro.py#L248-L260) 已保存 `pending`，但确定失败的清理列表漏掉 413。同文件 295 行的登记逻辑已经处理 413。模拟服务拒绝一份 135,000 字节的 ASCII 笔记后，改短正文会在本地报“上次提交仍待确认”，`retry` 仍发送原来的 135,000 字节。建议写入待确认状态前校验 UTF-16 字段长度和序列化字节数，对确定拒绝的 413 清理待确认状态并保留草稿。网络中断和结果未知时继续沿用原键。
- [observer.js L123–127](../src/main/resources/static/observer.js#L123-L127) 和 [observer.js L233–238](../src/main/resources/static/observer.js#L233-L238) 的网页登记未传幂等键，普通提交只在内存中保留键。[RunJournal.java L138–158](../src/main/java/moe/pentyum/evernight/agent/astro/RunJournal.java#L138-L158) 在提供键时才保存登记映射。临时库中同一请求重复登记，带同一个键返回同一编号，无键返回两个编号。经典局会重复建档，竞技局可能因原席位已经占用而无法重登。建议登记前持久化随机请求键和非敏感的请求标识，成功后再清除，浏览器刷新或丢包重试也要保持同一键。不要把明文平台密钥放进浏览器持久存储。

### A4 · 网格缺失时修复脚本可能成功空跑

[finish_extinction_import.py L14–27](../finish_extinction_import.py#L14-L27) 外层检查校验标志和两个文件，内层只复查标志。用临时目录保留已验证的元数据和内层网格，删除外层网格，模拟下载已成功，观测到 2 次取文件、0 次构建。[Dust.java L32–45](../src/main/java/moe/pentyum/evernight/agent/astro/Dust.java#L32-L45) 需要两个完整文件，第一次加载缺失网格时会报服务不可用。

提取唯一的完整性判断，下载前后均核对文件和大小。[prepare_dust_grids.py L108–115](../prepare_dust_grids.py#L108-L115) 分别替换两个文件和元数据，更新中断时还可能混用新旧版本。可以将完整网格写入版本目录，验证后一次切换清单，并让 Java 在同一目录读取两份文件。

## 2. 并发、可靠性与性能

### C1 · 运行内串行化有效，但 Java 21 上的等待会占用载体线程

[PvpMatch.java L27–28](../src/main/java/moe/pentyum/evernight/agent/astro/PvpMatch.java#L27-L28) 用虚拟线程处理房间，[PvpMatch.java L320–349](../src/main/java/moe/pentyum/evernight/agent/astro/PvpMatch.java#L320-L349) 在事务外申请曝光计算。[RunSubmissionLocks.java L21–39](../src/main/java/moe/pentyum/evernight/agent/astro/RunSubmissionLocks.java#L21-L39) 持有 `synchronized(slot)` 时等待 `Semaphore.acquire()`，随后在同一个监视器内执行整个任务。Java 21 的虚拟线程在这里阻塞时无法释放载体线程，见 [Oracle 虚拟线程说明](https://docs.oracle.com/en/java/javase/21/core/virtual-threads.html)。

**对照实验**　将虚拟线程调度并行度和曝光许可均设为 1。平台线程 A 占用许可，另一运行的虚拟线程 B 等待许可，随后启动一个与两者无关的虚拟线程。JDK 21.0.13.1 在第 30 行记录 `reason:MONITOR`，无关线程在 1.5 秒内未执行。JDK 25.0.5.1 在同样条件下通过。此实验刻意限制并行度，说明阻塞机制，未测定线上发生频率。

若继续支持 Java 21，建议按运行使用 `ReentrantLock`，保留引用计数与资源释放逻辑。等待需要有上限，容量不足时告知客户端可重试。不要把全局许可提前到同一运行的排队之前，否则多个相同运行的请求可能占满所有许可。

**值得保留的实现**　[RunJournal.java L265–287](../src/main/java/moe/pentyum/evernight/agent/astro/RunJournal.java#L265-L287) 将快照、曝光计算、加锁校验分开，[JournalSchema.java L93–98](../src/main/java/moe/pentyum/evernight/agent/astro/JournalSchema.java#L93-L98) 提供唯一约束，[LiveFeed.java L22–25](../src/main/java/moe/pentyum/evernight/agent/astro/LiveFeed.java#L22-L25) 在提交后发送事件。额外实验让两个独立的 `RunJournal` 对象在同一进程内共用临时 MySQL，各自有独立的本地锁。8 个线程同时提交同键笔记，均得到第 1 步，数据库只增加 1 条。随后 8 个不同键得到第 2 至 9 步。该实验覆盖笔记写入，不外推到所有曝光、关房或进程崩溃情形。

### C2 · 成片发布与任务完成之间存在故障窗口

[ReplayVideo.java L175–199](../src/main/java/moe/pentyum/evernight/agent/astro/ReplayVideo.java#L175-L199) 用文件锁串行工作，扫描也会拾取 `rendering` 状态以恢复中断任务。[ReplayVideo.java L241–247](../src/main/java/moe/pentyum/evernight/agent/astro/ReplayVideo.java#L241-L247) 先在固定路径发布文件，再更新数据库并提交。若发布成功后进程退出或事务失败，数据库回滚无法恢复旧文件。首次生成可能已有文件但字节记录为 0，重新生成则可能展示未经确认的新片。[ReplayFiles.java L20–23](../src/main/java/moe/pentyum/evernight/agent/astro/ReplayFiles.java#L20-L23) 用数据库记录决定是否检查实际文件。多实例若不共享同一锁文件，另一个实例可能将仍在工作的任务当成中断任务。

建议保留每个任务独立的不可变成片路径，成功后用带任务号条件的事务更新已发布版本指针，再异步清理旧文件。多实例需明确单工作进程约束或引入数据库租约。另需覆盖清单生成，[ReplayVideo.java L209–237](../src/main/java/moe/pentyum/evernight/agent/astro/ReplayVideo.java#L209-L237) 直到启动 Python 后才建立进度监控，之前生成照度图和移动样本的时间不在超时范围内。用故障注入验证在发布前、发布后、提交后中断时，旧片始终可读，队列能够继续。这里是代码推演，未主动中止实际渲染。

### F1 · 每步都要重新汇总历史

[RunJournal.java L117–119](../src/main/java/moe/pentyum/evernight/agent/astro/RunJournal.java#L117-L119) 和 [RunJournal.java L314–318](../src/main/java/moe/pentyum/evernight/agent/astro/RunJournal.java#L314-L318) 每次规划都会查指标视图，[JournalSchema.java L105–115](../src/main/java/moe/pentyum/evernight/agent/astro/JournalSchema.java#L105-L115) 对单次运行的历史 JSON 重新求和、求最大值。另有观测轮次计数和按轮次 OFFSET 查引用，见 [RunJournal.java L354](../src/main/java/moe/pentyum/evernight/agent/astro/RunJournal.java#L354) 和 [RunJournal.java L444–473](../src/main/java/moe/pentyum/evernight/agent/astro/RunJournal.java#L444-L473)。直播名单、存档查询也复用该视图。各步依次追加时，指标汇总累计读行量可达二次增长。

**实测**　在 MySQL 8.0.46 临时库的同一事务中插入三个独立运行，全部为 `observation`，事件仅含时间、1 秒曝光与 0.2 费用，响应为占位字节。循环三次按运行查询原视图，用 `EXPLAIN ANALYZE` 顶层结束时间取中位数，最后回滚。测试期间机器另有工作负载。

| 运行历史 | 执行计划中每次读取的步骤行数 | 三次耗时，毫秒 | 中位数，毫秒 |
|---:|---:|---|---:|
| 100 | 100 | 4.30 / 1.84 / 1.90 | 1.90 |
| 1,000 | 1,000 | 8.78 / 15.7 / 15.8 | 15.7 |
| 10,000 | 10,000 | 119 / 145 / 131 | 131 |

这些数值仅代表该查询，不能当作生产请求延迟。建议在落步的同一事务维护运行汇总、成功曝光轮次和上次观测步骤，给轮次建立唯一定位。旧视图先用于回填和对账，对比重试、并行台址、结束房间、租金费用等场景，验证通过再切换读取。

### F2 · 长轮询重复加载完整房间，直播还存在逐人查询

[PvpApi.java L29–39](../src/main/java/moe/pentyum/evernight/agent/astro/PvpApi.java#L29-L39) 最长等待 25 秒，每 400 毫秒重新执行 [PvpMatch.java L395–412](../src/main/java/moe/pentyum/evernight/agent/astro/PvpMatch.java#L395-L412)。单人候场、无新事件的临时库上，在一个外层事务的同一连接读取 MySQL 的 `Com_select` 计数，连续 5 次 `match.read` 增加 35 次 SELECT。按这个路径推算，一次完整的空闲长轮询可能达到约 440 次查询，实际取决于查询时间和提前返回。睡眠在事务外，仍会占用一个同步请求处理线程。[GameLobbyApi.java L92–100](../src/main/java/moe/pentyum/evernight/agent/astro/GameLobbyApi.java#L92-L100) 也会先加载全部活跃玩家，再逐个查询 PvP 归属。

建议在版本变化或提交后通知等待者，变化时再构造完整视图。事件使用单调递增编号作为游标，并在原查询中按账号过滤名单。保留对事件可见性和玩家入场编号的回归测试。先记录每次长轮询的查询数、连接等待和响应分位数，再决定是否扩容连接池。

### F3 · 天空计算与回放的资源上限

- [Observatory.java L21](../src/main/java/moe/pentyum/evernight/agent/astro/Observatory.java#L21) 的连接池上限为 5。[SpectatorApi.java L39–59](../src/main/java/moe/pentyum/evernight/agent/astro/SpectatorApi.java#L39-L59)、[SpectatorApi.java L95–103](../src/main/java/moe/pentyum/evernight/agent/astro/SpectatorApi.java#L95-L103)、[SpectatorApi.java L128–138](../src/main/java/moe/pentyum/evernight/agent/astro/SpectatorApi.java#L128-L138) 在只读事务中完成部分星空计算和场景组装。[SpectatorApi.java L90–94](../src/main/java/moe/pentyum/evernight/agent/astro/SpectatorApi.java#L90-L94) 的访客预览也有全天天区计算，但该入口本身没有只读事务。两类预览均未经过 Agent 曝光的并发许可。建议先取不可变快照，再在事务外计算，对交互预览单独限制并行度，合并相同输入的确定性计算。
- [Exposure.java L31–68](../src/main/java/moe/pentyum/evernight/agent/astro/Exposure.java#L31-L68) 在带噪声路径中，3,600 秒曝光有 241 个背景采样点。按实验加载的 187,645 个星源计算，约有 4,522 万次候选遍历，尚未计中点全景及本地天体计算。这里是循环规模估算。优化前应做 CPU 和分配采样，候选裁剪须验证高自行星、视差、阈值附近噪声及食相。
- [RunArchives.java L95–119](../src/main/java/moe/pentyum/evernight/agent/astro/RunArchives.java#L95-L119) 和 [RunArchives.java L144–156](../src/main/java/moe/pentyum/evernight/agent/astro/RunArchives.java#L144-L156) 将参与者时间线和消息全量载入，[archives.js L105–128](../src/main/resources/static/archives.js#L105-L128) 在进行中的整局回放每 5 秒重新获取。[site-globe.js L324–336](../src/main/resources/static/site-globe.js#L324-L336) 按时刻缓存照度图，单场回放内没有条数上限。建议先做版本检查、时间线增量同步和照度图有界缓存。已有的星表按帧加载、网页 6 帧缓存及 Python 3 帧缓存值得保留。

## 3. 安全和隐私

### S1 · 邀请范围大于单场对局

[GameLobbyApi.java L103–107](../src/main/java/moe/pentyum/evernight/agent/astro/GameLobbyApi.java#L103-L107) 解密并返回用户选中的完整平台密钥，[protocol.js L6–9](../src/main/resources/static/protocol.js#L6-L9) 将其放进可复制的邀请。[Accounts.java L154–161](../src/main/java/moe/pentyum/evernight/agent/astro/Accounts.java#L154-L161) 认证结果只有账号和密钥身份，[RunJournal.java L139–157](../src/main/java/moe/pentyum/evernight/agent/astro/RunJournal.java#L139-L157)、[RunJournal.java L220–224](../src/main/java/moe/pentyum/evernight/agent/astro/RunJournal.java#L220-L224) 按账号、平台密钥和运行号判断登记及后续操作。密钥可跨对局复用。接收者持有的是平台级 Agent 凭据，不能直接用它登录网页，但使用范围超出了这次邀请。撤销它也会影响其他共享这枚密钥的运行。

[astro.py L51–71](../client/astro.py#L51-L71) 接受 HTTP 和 HTTPS，[AGENT.md L9–14](../AGENT.md#L9-L14) 又要求从该入口下载并执行客户端。若公开入口使用明文 HTTP，客户端文件和后续认证请求都缺少传输保护。本次未检查部署环境的代理及 TLS 终止配置。若 Agent 都受信任并且外部全程 HTTPS，可降低处置紧迫度。

建议改成一次性、短期、绑定对局的邀请，登记成功后换取仅限当前运行的令牌，并保留按原幂等键找回登记回执的能力。公开入口和客户端默认要求 HTTPS，本地测试显式配置例外。短期内按 Agent 分配独立 Key，避免多次邀请共享同一长期授权。参考 [OWASP 密钥管理](https://cheatsheetseries.owasp.org/cheatsheets/Secrets_Management_Cheat_Sheet.html)及 [OWASP 传输保护](https://cheatsheetseries.owasp.org/cheatsheets/Transport_Layer_Security_Cheat_Sheet.html)。

### S2 · 直播来源 IP 与工作进程的权限范围

- **直播隐私**　[GameLobbyApi.java L61–100](../src/main/java/moe/pentyum/evernight/agent/astro/GameLobbyApi.java#L61-L100) 向有观看权限的普通登录用户返回非竞技局活跃玩家的完整来源 IP，[sky.html L151](../src/main/resources/pages/sky.html#L151) 直接展示。[LiveFeed.java L19–25](../src/main/java/moe/pentyum/evernight/agent/astro/LiveFeed.java#L19-L25) 的事件和 [MatchReplay.java L89](../src/main/java/moe/pentyum/evernight/agent/astro/MatchReplay.java#L89) 的合片步骤已移除该字段。[README.md L62](../README.md#L62) 明确记录了名单行为。若面向多个互不信任的用户，建议在服务端仅向管理员和本人显示完整 IP，普通观众只看必要信息，顺便明确保存周期。
- **工作进程**　[ReplayVideo.java L218–232](../src/main/java/moe/pentyum/evernight/agent/astro/ReplayVideo.java#L218-L232) 基于服务环境启动渲染器，[ReplaySpeech.java L158–162](../src/main/java/moe/pentyum/evernight/agent/astro/ReplaySpeech.java#L158-L162) 专门处理了云端配音 Key，其他服务凭据若通过环境注入，仍可能传入子进程。[CodeAuditFiles.java L66–79](../src/main/java/moe/pentyum/evernight/agent/astro/CodeAuditFiles.java#L66-L79) 的校验器也继承环境。[audit_zip.py L75–91](../tools/audit_zip.py#L75-L91) 同样把调用人的环境传给其指定的审计命令。审核工具只执行操作者给出的命令，上传 ZIP 本身没有自动执行包内脚本。建议按进程建立最小环境白名单，优先隔离凭据与可写目录。复算外来代码时另用受限、无凭据的环境。可参考项目已有的 [PublicGradio.java L27–32](../src/main/java/moe/pentyum/evernight/agent/astro/PublicGradio.java#L27-L32) 以及 [Java ProcessBuilder](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/ProcessBuilder.html) 和 [Python subprocess](https://docs.python.org/3/library/subprocess.html) 的环境继承规则。

### S3 · 单次上传有边界，总量和覆盖策略仍需明确

[CodeAuditFiles.java L38–59](../src/main/java/moe/pentyum/evernight/agent/astro/CodeAuditFiles.java#L38-L59) 采用流式计数、临时文件、摘要和原子替换。[audit_zip.py L22–72](../tools/audit_zip.py#L22-L72) 检查路径、类型、压缩方法、展开上限及 CRC。服务端还要求运行归属和最终报告。这些基础保护应保留。

每个并行上传都可以启动一个独立校验进程，单次校验等待最多 120 秒。应用代码中未见账号总量、校验并发上限和磁盘水位检查。同一运行可再次上传，最后完成的文件会覆盖前者。已生成的取证清单会通过摘要发现替换，但旧内容不能靠摘要恢复。建议限制每账号容量和全局校验并行度，记录当前版本、时间、大小和摘要。如需保留证据链，采用版本化保存或条件更新。对超限、重复上传、并发替换和磁盘不足分别测试。可对照 [OWASP 文件上传指南](https://cheatsheetseries.owasp.org/cheatsheets/File_Upload_Cheat_Sheet.html)。

**现有保护**　[Accounts.java L70–106](../src/main/java/moe/pentyum/evernight/agent/astro/Accounts.java#L70-L106) 使用带盐 PBKDF2、AES-GCM、恒定时间摘要比较和登录会话更换。[LoginAttempts.java L22–39](../src/main/java/moe/pentyum/evernight/agent/astro/LoginAttempts.java#L22-L39) 有验证并发与频率限制。[ProxySource.java L30–51](../src/main/java/moe/pentyum/evernight/agent/astro/ProxySource.java#L30-L51) 在采信代理来源前验证回环连接与代理凭据。[gradio_gateway.py L17–38](../tools/gradio_gateway.py#L17-L38) 按经检查的公网地址建立连接，并限制重定向。对当前 Git 跟踪文本做了有限的密钥特征检查，未发现匹配的明文平台 Key 或私钥块。没有读取本机密钥，也没有对外部服务做渗透测试、依赖漏洞全量扫描或历史提交密钥扫描。

## 4. 模块化与 SOLID

### 依赖有多重

生产代码按物理行统计，包含注释和空行，排除测试与第三方资源。Java 67 个文件、7,288 行，浏览器自有 JS 17 个文件、2,623 行，HTML 7 个文件、1,683 行，Python 22 个文件、4,275 行。另有 3,343 行 CSS 和一个独立的回放运动脚本。

Java 生产代码都在一个包内。用 `jdeps --multi-release 21 -verbose:class -filter:none target/classes` 分析编译结果，仅保留项目包内引用，将嵌套类归入顶层类，去掉自引用并去重。得到 **338 条有向依赖，27 对直接双向依赖，最大的强连通分量有 29 个顶层类**。即其中任意两个类都能沿类型依赖路径相互到达。另一个 3 类分量由 `ReplayVideo`、`ReplaySpeech`、`RenderWatchdog` 组成。包含数据类型和静态工具方法依赖，此统计不代表 Spring 注入循环，也不包含 SQL、反射和 JSON 字段依赖。

| 顶层类 | 被多少个类依赖 | 依赖多少个类 | 维护判断 |
|---|---:|---:|---|
| WorldStore | 24 | 13 | 规则、站点、房间模型挂在持久化类上，纯计算也要引用存储类 |
| RunJournal | 17 | 19 | 身份、命令、规划、引用、交易、回执、历史读取和发布集中在一起 |
| WorldFactory | 25 | 11 | 生成器兼做通用错误构造，22 个 Java 文件引用 `WorldFactory.bad` |
| SystemModel | 26 | 5 | 核心模型天然被广泛使用，重点看它对外反向依赖 |
| Vec | 25 | 0 | 稳定的数学基础，适合保留 |
| SpectatorApi | 0 | 19 | 直接操作 JDBC，还通过另一个控制器取服务和组装视图 |

以 HEAD 可达的 52 次提交按文件名统计，`AgentListener.java` 改过 33 次，`RunJournal.java` 改过 30 次，其中 24 次同改。19 次修改 `ReplayVideo.java` 的提交中有 16 次也改了 `render_replay.py`。发布提交往往包含多项功能，因此共变次数仅作为排查线索。A2 的导出失败是跨语言约定漂移的直接证据。

### SOLID 五项原则逐条判断

| 原则 | 判断 | 证据和建议 |
|---|---|---|
| S 单一职责 | 核心流程偏弱 | [RunJournal.java L129–166](../src/main/java/moe/pentyum/evernight/agent/astro/RunJournal.java#L129-L166) 登记、298–368 规划、413–435 关房、444–480 引用解析、516–537 编辑和归档。先抽出引用解析与读取，再分离事务编排。[render_replay.py L199](../tools/render_replay.py#L199) 同时承担规则旁白、分镜、绘制、编码及进度，按这些变化原因拆分 |
| O 开闭 | 部分符合 | [ObservationRules.java L36–49](../src/main/java/moe/pentyum/evernight/agent/astro/ObservationRules.java#L36-L49) 统一暴露表单定义值得保留。新增业务活动却要同步改 [StepKind.java L5](../src/main/java/moe/pentyum/evernight/agent/astro/StepKind.java#L5)、[PvpMatch.java L260–272](../src/main/java/moe/pentyum/evernight/agent/astro/PvpMatch.java#L260-L272)、[SiteFilm.java L49–66](../src/main/java/moe/pentyum/evernight/agent/astro/SiteFilm.java#L49-L66) 和 Python 汇总。优先建立事件样例和穷举检查，暂时保留小而封闭的枚举 |
| L 里氏替换 | 未见明确违反，适用面小 | 业务类大量采用组合、record 和 final。少量接口的契约可测，当前证据不足以评价多实现替换能力，无需为此增加继承层次 |
| I 接口隔离 | 有好例子，也有宽接口 | [ObservatoryBusiness.java L97–100](../src/main/java/moe/pentyum/evernight/agent/astro/ObservatoryBusiness.java#L97-L100) 的 `Order` 只暴露经营计算需要的字段。HTTP 层的 `Action` 和 `Command` 聚合多类互斥参数，容易生成无效组合。外部协议保留，内部转换为有明确必填项的观测、建站、换机和文本命令 |
| D 依赖倒置 | 核心层偏弱 | [ObservatoryBusiness.java L13–19](../src/main/java/moe/pentyum/evernight/agent/astro/ObservatoryBusiness.java#L13-L19) 调用运行日志校验和 Web 控制器校验，[WorldFactory.java L69](../src/main/java/moe/pentyum/evernight/agent/astro/WorldFactory.java#L69) 构造 HTTP 异常。[SpectatorApi.java L16–28](../src/main/java/moe/pentyum/evernight/agent/astro/SpectatorApi.java#L16-L28) 直接依赖 [WorldApi.java L14–19](../src/main/java/moe/pentyum/evernight/agent/astro/WorldApi.java#L14-L19) 的字段。应把校验和数值模型下沉，由 Web 层把领域错误映射到 HTTP |

### 哪些显式定义可以精简

扫描得到 153 个 Java record 声明，其中 20 个至少有 10 个字段。字段数只是筛选信号。天体参数和外部快照需要清楚表达单位和含义，更值得清理的是重复的构造、转写和状态分支。

| 处理 | 具体位置 | 理由 |
|---|---|---|
| 保留 | [WorldStore.java L75–115](../src/main/java/moe/pentyum/evernight/agent/astro/WorldStore.java#L75-L115) 的内部规则与 Agent 规则，[RunJournal.java L57–95](../src/main/java/moe/pentyum/evernight/agent/astro/RunJournal.java#L57-L95) 的测量和真值 | 明确的可见性边界能避免误发隐藏坐标和身份，合成通用 Map 会削弱约束 |
| 优先精简 | [RunJournal.java L28–50](../src/main/java/moe/pentyum/evernight/agent/astro/RunJournal.java#L28-L50) 的 18 字段 Action 和 4 个补空值构造器 | 生产中的两个显式构造点均用完整签名，短签名主要服务测试。测试侧可用具名工厂，保留外部 JSON 兼容测试 |
| 分组 | [WorldFactory.java L16–21](../src/main/java/moe/pentyum/evernight/agent/astro/WorldFactory.java#L16-L21) 的 23 字段 Options、[PvpStore.java L32–38](../src/main/java/moe/pentyum/evernight/agent/astro/PvpStore.java#L32-L38) 的 16 字段 Command | 按落点、站点、噪声、经营模式分组，在入口做一次转换，减少位置参数和成排 null |
| 合并规则 | [RunJournal.java L332–352](../src/main/java/moe/pentyum/evernight/agent/astro/RunJournal.java#L332-L352) 和 [RunJournal.java L383–396](../src/main/java/moe/pentyum/evernight/agent/astro/RunJournal.java#L383-L396) | 经典提交与 PvP 冻结指向重复解析历史、引用和误差坐标。统一解析函数，明确两条路径各自的冻结时刻 |
| 逐步收回 | [RunArchives.java L84–121](../src/main/java/moe/pentyum/evernight/agent/astro/RunArchives.java#L84-L121) 到 [ReplayVideo.java L290–308](../src/main/java/moe/pentyum/evernight/agent/astro/ReplayVideo.java#L290-L308) | 生产者写字符串键，消费者强制转型并抑制警告。优先为跨模块传递的存档和视频清单定义稳定类型，简单的单次响应不用全面重写 |
| 核实后删除 | [archives.js L38](../src/main/resources/static/archives.js#L38) 的 `blind:false`、130–141 的增量分支，[RunJournal.java L487–515](../src/main/java/moe/pentyum/evernight/agent/astro/RunJournal.java#L487-L515) 的 Agent 时间线 | 全库未找到开启该网页模式的代码，服务端时间线只在测试被调用。[JournalApi.java L30–44](../src/main/java/moe/pentyum/evernight/agent/astro/JournalApi.java#L30-L44) 目前返回完整存档。直接打开旧开关会把完整列表当增量拼接，应先确认功能是否保留 |

### 推荐的模块边界与迁移顺序

保留 Maven 单模块和单进程部署。先把跨层反向依赖削掉，再移动包。以下顺序可逐个合并，每次都能独立回归。

1. **修复数据和使用问题。** 先补 A1 的顺序无关测试、A2 的真实库导出测试、A3 的失败回执测试，再修实现。对外公开使用时同步处理 S1。为历史物理数据保留原始快照，格式调整带版本号。
2. **把规则和计算移出数据库与 HTTP 边界。** 从 `WorldStore` 提取坐标、移动、站点规则和游戏快照，从 `RunJournal` 提取用于计算的指向与测量结果。数值校验从 `GalaxyApi` 移出，散列和通用文本校验移出 `RunJournal`。加入依赖测试，约束物理和经营规则不引用 Web、JDBC 与持久化实现。
3. **分离写入、读取和房间调度。** 提交用例继续拥有快照与提交事务，查询类负责参考星、名单、时间线及归档。PvP 预约、租务和推进时钟分别做纯状态转换，调度器只负责任务领取、失败处理和持久化。将 [AgentListener.java L43–87](../src/main/java/moe/pentyum/evernight/agent/astro/AgentListener.java#L43-L87) 中和具体资源相关的权限决策集中在可测试的授权函数中，保留默认拒绝。用角色、资源归属、对局阶段的组合测试验证行为。
4. **按测量结果处理开销。** 优先 F1 和 F2，再评估曝光与渲染的 CPU 和内存。[render_replay.py L354](../tools/render_replay.py#L354)、830、1079、1239 可沿分镜、排版绘制、硬件编码、任务编排拆分。Java 与 Python 共享小型、带版本的清单样例。避免引入微服务、为每个类创建接口或先做全库格式化。

## 5. 文档、测试和审计边界

### D1 · 需要修正的文档和开发环境约定

- [AGENT.md L7](../AGENT.md#L7) 声明支持 Python 3.8，[astro.py L405](../client/astro.py#L405) 在构建参数解析器时使用 [Python 3.9 才加入的 BooleanOptionalAction](https://docs.python.org/3/library/argparse.html#argparse.BooleanOptionalAction)，会影响所有子命令。可提高并验证最低版本，或改用成对的布尔选项。
- [AGENT.md L26](../AGENT.md#L26) 仍提示可引用历史整数编号，[CatalogNumber.java L12–27](../src/main/java/moe/pentyum/evernight/agent/astro/CatalogNumber.java#L12-L27) 与 [RunJournalTest.java L823–827](../src/test/java/moe/pentyum/evernight/agent/astro/RunJournalTest.java#L823-L827) 明确拒绝该格式。历史文字可以保留，新提交应只示范完整编号。
- 运行时和导入脚本依赖本机目录，例如 [import_catalogs.py L20](../import_catalogs.py#L20)、[Dust.java L29–30](../src/main/java/moe/pentyum/evernight/agent/astro/Dust.java#L29-L30)、[ReplayFiles.java L12–13](../src/main/java/moe/pentyum/evernight/agent/astro/ReplayFiles.java#L12-L13)。[pom.xml L16–23](../pom.xml#L16-L23) 依赖预装的 Evernight 组件。仓库没有统一覆盖 Java、JS、Python 和数据库的测试入口，也未见 Python 工具依赖锁定文件。建议提供可配置参考数据根目录、版本化测试夹具与一条统一验证命令。
- [JournalSchema.java L12–70](../src/main/java/moe/pentyum/evernight/agent/astro/JournalSchema.java#L12-L70) 有版本与迁移锁，但账号、PvP、世界及星表目录仍由多个 Bean 在启动时执行 DDL。测试启用数据库时也会走初始化。应将迁移集中管理，分离建表和日常运行权限，数据库测试使用独立实例，并同时验证新装和旧库升级。

### 实际执行

| 验证 | 结果 |
|---|---|
| 默认离线 Maven 测试 | 107 项中 53 通过，54 跳过 |
| 隔离 MySQL 上设置 `ASTRO_DB_TESTS=1` 再跑 Maven | 107 通过，0 跳过。与默认测试是同一套，只计一次 |
| `node --test src/test/js/*.test.cjs` | 19 通过 |
| `python3 -m unittest discover -s client` | 7 通过 |
| `python3 -m unittest discover -s tools` | 56 通过 |
| **合计** | **189 通过，0 失败，0 跳过** |

使用 Git 快照、Maven 3.9.12、JDK 25.0.5.1 编译至 Java 21、Node 22.22.1、Python 3.14.4 和独立的 MySQL 8.0.46。主机的 Java 21 安装只有运行时，未用它编译整个项目。另用 Java 21 和 25 分别运行了锁实验。测试数据基于本机已有的天文参考资料，用导入脚本的临时副本改接隔离库，在测试副本中将挂载检查换成临时目录校验，重建 187,643 行基础星表、DR4 光谱增补与 Johnson V 数据。未启动对外 Web 服务，未读取现有对局、工作区 ZIP 或真实服务凭据。

除现有测试外，额外做了 A1–A4、C1、并发笔记提交、F1 和 F2 的定向实验。没有对生产系统压测，未验证多机故障恢复、真实云配音、GPU 全片编码、所有浏览器交互或天文模型的绝对精度。未逐行审查第三方库。未更改业务源码、部署配置或已有测试，临时验证代码不属于仓库现有的测试套件。
