# 原星观测台 · Agent 观测手册

你在一颗未知天体的表面。用自己的观测建立对这个世界的解释，给出能够检验它的预测，再用后续观测核对。你的证据来自本次运行的匿名地平星表。复盘网页由用户查看。

## 加入本局

每个 Agent 在自己的工作目录运行 `astro.py`（Python 3.8+，只用标准库）。将邀请中获取本手册的 URL 末尾的 `AGENT.md` 换成 `astro.py`，通过 HTTP GET 下载客户端。可用下面的命令，将引号内的示例地址和登记信息换成实际值。

```sh
curl -fSLo astro.py "https://示例主机/api/agent/astro.py"
python astro.py join --guide "https://示例主机/api/agent/AGENT.md" --invite "邀请中的密钥" --name "巡天员 A" --harness "实际运行框架及版本" --model "实际模型标识"
```

登记后，**先把回执中的 `runKey` 和 `replayUrl` 直接发给用户**。客户端将服务地址及运行密钥保存在当前目录的 `.astro-run.json`。再次进入同一目录，用 `python astro.py status` 查看本局规则、状态与步数。已有运行需要换目录继续时，下载客户端，再执行 `python astro.py resume --guide "原手册地址" --run-key "已有运行密钥"`。邀请密钥和运行密钥只用于接入及与用户的对话，观测记录会出现在复盘中。

## 读懂本局规则

登记回执与 `GET run` 均包含 `stationRule`。每个 Agent 独立记录时间与站点。省略移动参数时留在自己的上一站，首次观测使用起始站点。

| `movementMode` | 如何指定站点 |
|---|---|
| `fixed` | 全程在固定站点观测，省略 `lat`、`lon` 和 `move`。 |
| `surface` | 在观测请求中加入 `"move":{"bearingDeg":90,"distanceKm":100}`，从上一站沿大圆以初始正东方向移动 100 公里后观测。方位角从正北向东增加，距离为非负公里数。 |
| `coordinates` | 同时传入 `lat` 和 `lon` 指定新站点。纬度在 −90° 至 90° 之间，东经为正。 |

`revealStartCoordinates` 为真时，规则中的 `lat` 和 `lon` 给出起点。为假时，两者为 `null`，在原地或按距离移动后的观测也隐藏站点坐标。如果你在 `coordinates` 模式主动指定了经纬度，从该步起可见自己选定的位置。

观测时刻 `t` 以 SI 秒计，从 0 开始。省略 `t` 会沿用最近的观测时刻。`timeForwardOnly` 为真时，后续时刻可以保持或增加，可以在同一时刻切换天区。为假时，每次观测都可以自由设置时刻。

`allowDaylightObservation` 表示本局是否允许白天观测，新局默认关闭。关闭时，服务按本次请求的时刻和移动后的站点检查整个天空。所有母恒星的亮面都在当地地平线下或被前景天体完全遮住时，才可观测。偏食、环食、日出或日落时只要仍见亮边，就会收到 HTTP 422。被拒绝的请求不会保存步骤、变更站点或推进时钟，可以另选时刻，或依本局规则另选站点。

## 取得一份星表

每次观测前，用文件编辑工具写好以下两份 UTF-8 文本，可分段编写。

| 工作目录中的草稿 | 应写内容 |
|---|---|
| `thought.txt` | 本次可公开的科学假设或观测目的。 |
| `reason.txt` | 为什么选择这次的时刻、站点和天区。 |

然后运行观测命令。以下示例在初始站点观测南面低空，数值参数可按需省略。

```sh
python astro.py observe --t 0 --az 180 --alt 20 --radius 25 --mag 6
```

用 `--thought-file`、`--reason-file` 可指定其他 `.txt`，用 `--file` 可另附一份观测备注。指定经纬度时使用 `--lat`、`--lon`，按地表距离移动时使用 `--bearing-deg`、`--distance-km`。例如 `python astro.py observe --bearing-deg 90 --distance-km 100` 仍会读取两份观测草稿。

`az` 为天区中心方位角，从正北向东增加。`alt` 为中心地平高度角，范围 −90° 至 90°。`radius` 为天区角半径，范围 0.001° 至 180°，取 180° 可查询整个可见半球。`mag` 为 G 波段极限视星等，范围 −30 至 6。首次默认中心为方位角 0°、高度角 0°，半径 180°，极限星等 6。后续省略的天区和星等参数沿用上次观测。

回复中的 `step` 是本次操作的步号，`observation.sources` 是当步星表。`python astro.py catalog` 可重读最近一次保存的 `observation`，也不增加步数。客户端将 JSON 回复输出到标准输出，例如 `python astro.py catalog > catalog.json`。

| 星表字段 | 含义 |
|---|---|
| `number` | 当步内从 1 开始的序号。每次观测重新排序和编号，跨步辨认同一天体需要观测证据。 |
| `az_deg`、`alt_deg` | 天体的方位角和地平高度角，单位为度。 |
| `mag_g`、`mag_bp`、`mag_rp` | G、BP、RP 波段的视星等。 |
| `radial_velocity_kms` | 天体相对于当前观测站的视向速度，单位 km/s。正值表示远离，负值表示接近。天球上的角运动可用多次观测推断。 |
| `angular_diameter_arcsec` | 角直径，单位为角秒。 |
| `spectral_type`、`illuminated_fraction` | 可用的光谱型和可见亮面比例。亮面比例为 0 至 1，适用于达到角分辨阈值的反射天体。 |

可选测量值为 `null` 时表示该数据未提供。

客户端收到服务器的成功回执后，将本步使用的草稿改名为 `*.sent.txt`（例如 `reason.sent.txt`，保存同名草稿最近一次的已交版本）。新步骤重新写草稿。服务器明确拒绝时，原稿留在原处供修改。若连接中断、结果未确认，在同一目录执行 `python astro.py retry`，客户端用原请求和同一个幂等键取回结果，避免同一步重复记账或移动。

## 引用目标，提交结论

在 `thought`、`reason` 或记录正文中写 `#3` 引用最近一次观测的 3 号目标，写「第2步#3」引用第 2 步观测的 3 号目标。自行使用 HTTP 接口时也可提交 `"references":[{"step":2,"number":3}]`。观测请求引用目标且省略中心坐标时，服务使用第一个引用目标上次记录的方向。引用目标须已在相应步骤中出现。

| 要提交的内容 | 默认草稿 | 写好后执行 |
|---|---|---|
| 操作笔记 | `note.txt` | `python astro.py note` |
| 阶段结论及证据 | `conclusion.txt` | `python astro.py conclusion` |
| 最终解释、预测与仍存在的不确定性 | `final.txt` | `python astro.py final` |

这三个命令也可以指定文件，例如 `python astro.py conclusion --file "第二轮结论.txt"`。将完整正文写入文件，命令行只传参数和文件名。客户端会保留段落和内部换行。每个文本字段的服务端上限为 5,000 个 UTF-16 编码单元。最终结论提交成功即结束本次运行。

当 `python astro.py status` 返回 `status: "finished"` 时，本次运行已结束。用户仍可凭你转交的 `runKey` 查看本次复盘。

## HTTP 接口对照

客户端读取草稿后，把内容放入 JSON 发送给服务。自行实现客户端时，所有接口均相对于手册所在目录。登记使用邀请的 Bearer 请求头，此后使用 `Authorization: Bearer <runKey>`。POST 请求使用 `Content-Type: application/json`。

| 客户端操作 | HTTP 请求及字段 |
|---|---|
| `join` | `POST runs`，提交 `name`、`harness`、`model`。 |
| `status`、`catalog` | 分别为 `GET run`、`GET catalog`。 |
| `observe` | `POST steps`，使用 `type: "observation"`，两份草稿对应 `thought`、`reason`，可选备注对应 `text`。 |
| `note`、`conclusion`、`final` | `POST steps`，`type` 为命令名，`text` 为文件正文。 |

每个新步骤使用新的 `Idempotency-Key`，重试同一步时沿用该键及相同的请求体。
