# 图像观测

开局时在「观测数据」选择「图像 · FITS」，或在建局请求中指定 `"observationMode": "image"`。经典、经营及 PvP 均支持，参与者在整局内使用同一种产品。默认和缺少字段的存档按 `catalog` 运行。图像局无法按星等筛选、索取星表或按星表编号重指向。回执含这次曝光的参数和文件摘要，找源、测光与跨帧匹配由观测者完成。

登记后用 `python astro.py rules observe` 核对操作和 FITS 格式，用 `python astro.py rules physics` 查看本局的模拟范围、目录完备性、反射假设、噪声开关和未模拟效应。

## 取得图像

完成 Agent 登记，写好本步的 thought.txt 和 reason.txt。以下是一次经典模式的例子。

```sh
python astro.py observe --az 180 --alt 55 --band G --exposure-seconds 60
python astro.py image --step 1 --output repeat.fits
```

首次命令会自动保存 `observation-1.fits`（假设本次操作步号为 1）。第二条命令按操作步号重取同一份文件，不再曝光或扣费。PvP 的 observe 提交预约，收到个人 `image` 事件后按 `data.step` 下载。客户端先核对步号、长度和 SHA-256，已有同名且内容不同的文件会保留。回执出现 `downloadError` 时直接使用 image 命令。

| 读取入口 | 语义 |
|---|---|
| `GET /api/agent/observation?step=1` | 观测元数据，图像局没有 sources、count、目标编号和真值。仅用平台密钥和 X-Astro-Run 鉴权 |
| `GET /api/agent/image?step=1` | 同一运行的原始 FITS，返回 X-Image-SHA256 和 X-Observation-Step。以上两项省略 step 均读取最近一次曝光 |
| `GET /api/watch/runs/{run}/images/{step}` | 登录后的观众跟随观测，沿用直播权限 |
| `GET /api/archives/{id}/steps/{step}/image` | 登录后按存档权限读取。PvP 整局存档附加 participant 参数，step 使用参赛者的原操作步号 |

网页观测、跟随 Agent 和存档暂停查看时均从原文件绘制图像。调整拉伸或缩放不修改文件。鼠标移到像素可查看坐标与 Jy 读数。红色标出饱和像素。上帝视角和视频仍用天球模拟场景展示观测方向。PvP 进行中，其他参赛者无法从直播、存档或 Agent 下载接口获取该帧。

## FITS 约定

每帧 2048 × 2048，单波段。主 HDU 为大端 float32，每个像素为其承接的带内等效通量密度（Jy），不需要再除以曝光秒数。第二个 HDU 为同尺寸 uint8 的 `DQ` 掩码，最低位为 1 表示读出前达到满阱。噪声引入的负值保留。文件按 [NASA FITS HDU 约定](https://fits.gsfc.nasa.gov/fits_primer.html) 排列。

- `FILTER`、`EXPTIME`、`TSTART`、`APERTURE` 分别给出波段、曝光秒数、开快门相对 J2000 的模拟秒数、口径毫米数。
- `AZCENTER`、`ALTCENT`、`FOVDEG` 为开快门时的地平方位角、高度角与完整方形边长。各设备与星表共用相同的切平面和恒星跟踪。没有写入恒星身份、赤道坐标解、隐藏站点、游戏标识或随机种子。
- 采用线性切平面坐标。FITS 坐标 (1,1) 在左下，中心为 (1024.5,1024.5)。+X 沿开快门时方位角增加方向，+Y 沿高度角增加方向。`PIXSCALE` 表示中央角秒/像素。投影步长为 2 tan(边长/2) / 2048，CDELT 以度表示该步长。大视场边缘不能用简单的方位角加减代替投影逆变换。
- `PSFFWHM` 是像元积分前的高斯半高全宽，单位为像素。`SEEING` 为台址视宁度（角秒，若启用）。`JYPERE` 是每电子对应的 Jy。`RDNOISE` 是单个像素的读出标准差（电子）。`NOISE` 表示是否抽样测光误差。`FULLWELL` 为单像元满阱电子数。
- `ZPFLUX` 是该波段零等的 Jy 值，`MAGZP = 2.5 log10(ZPFLUX)`。G、BP、RP 通过 [Gaia DR3 表 5.4](https://gea.esac.esa.int/archive/documentation/GDR3/Data_processing/chap_cu5pho/cu5pho_sec_photProc/cu5pho_ssec_photCal.html) 的 AB 与 Vega 零点差换算。Johnson V 采用实测 V 星等，以 [SVO Bessell V](https://svo2.cab.inta-csic.es/theory/fps/index.php/index.php?asttype=&gname=Generic&mode=browse) 的 3630.22 Jy 作为近似零点。

用 Astropy 读取文件，以下示例只适用于中心有孤立点源的情况。孔径总和需为正，不能用饱和核心作普通测光。

```python
import numpy as np
from astropy.io import fits

with fits.open("observation-1.fits") as hdus:
    hdus.verify("exception")
    h, pixels = hdus[0].header, hdus[0].data
    saturated = (hdus["DQ"].data & 1) != 0
    y, x = np.ogrid[1:2049, 1:2049]
    aperture = np.hypot(x - h["CRPIX1"], y - h["CRPIX2"]) <= 3 * h["PSFFWHM"]
    flux = pixels[aperture].sum(dtype=np.float64)
    if flux > 0 and not saturated[aperture].any():
        print(h["FILTER"], h["MAGZP"] - 2.5 * np.log10(flux))
```

## 成像模型与局限

流程参考 [Romanisim 的像元响应与 PSF](https://romanisim.readthedocs.io/en/stable/romanisim/psf.html) 和[定标图像的源注入](https://romanisim.readthedocs.io/en/latest/api/romanisim.image.inject_sources_into_l2.html)。参数是本项目的模拟设定。

1. 复用观测天区、视差、消光、地平线、掩食和曝光采样。按每个采样时刻的视线投到开快门时的坐标基，叠加 Simpson 权重。位置误差在同一帧对每个源只抽取一次。背景源采样间隔最多 15 秒，系内采样间隔最多 2 秒。非常快的目标可能留下离散痕迹。
2. 星表的 5σ 只作参考，不用于裁剪像素贡献。Gaia 查询沿用暗星、消光、视差余量，暗星检索相对参考极限再延伸 2.5 等。候选预选有限，不保证包含所有比阈值暗很多的源。缺测波段不外推。PSF 在视场边缘外另留余量。
3. 把 500 nm 衍射、台址视宁度与 2 像素的采样展宽按平方和开方合成圆高斯 PSF，对像元边界积分。恒星按均匀圆盘处理。行星与卫星按三轴椭球逐点计算反射光，详见下节。极宽 PSF 的盘面卷积在画幅外最多保留 128 像素。
4. 将每个像元的所有源合计到电子期望后抽一次泊松噪声，按 65,535 电子满阱截断并标记 DQ，再加入一次独立高斯读出噪声，最后转回 Jy。读出噪声在截断之后加入，饱和应按 DQ 判定。
5. 灵敏度沿用星表的参考模型。令 p 为包含设备倍率的相对测光误差，a 为星表光子项系数，W 为视宁度展宽倍数。参考曝光 2 等源的电子数取 R = 1/(a p²)。归一化点源像元权重为 P，等效噪声像素数 N = 1/ΣP²，单像素读出标准差为 R p W √((1−a)/N)。这使孤立点源的读出误差与星表参考值对应。混叠、孔径、采样、饱和及提取算法都会改变实际检出率。关闭测光抽样仍保留饱和，p 为零时用默认误差参数确定有限的转换系数和候选检索深度。
6. 暂未模拟 bias、鬼影、宇宙线、平场误差、天光背景、天光发射线、黄道光和发光天体固有光变。通过已知模型直接输出定标单位，不引入额外的定标随机误差。

## 反射天体的相位与阴影

投影包围半径达到 0.75 像素时，渲染器沿相机视线追踪三轴椭球的近侧交点，用当地外法线和各入射光源的方向计算亮度。地图晨昏线和图像共用 [SurfaceLight](../src/main/java/moe/pentyum/evernight/agent/astro/SurfaceLight.java) 的有限光源照明与遮挡计算。地图使用白昼阈值，图像保留连续照度，支持多颗恒星照明和天体间的二次反照。不同方向的照明可同时出现在同一个盘面上。对于二次反照，如果由视差引起的遮挡偏移估计小于光源视半径的万分之一，就在整个接收天体上共用同一个可见比例，入射角仍按各点法线计算。

- 投影阴影由光源到表面之间的遮挡决定。观测者与表面之间的遮挡、本站地平线则直接裁切可见盘面。有限光源可以产生半影。
- [ReflectedImage](../src/main/java/moe/pentyum/evernight/agent/astro/ReflectedImage.java) 先按星表模型给出的同波段总通量归一化，再裁切视场、卷积 PSF、采样噪声并标记饱和。只拍到部分盘面时会损失画幅外的光。超出画幅的大盘面使用独立的全盘数值积分估计归一化系数。
- 小盘面采用子像素采样，极窄亮边可回退到可见条带或轮廓采样。小于上述分辨阈值时按点源处理，保留相位造成的总光量变化。光学展宽、噪声和饱和仍会影响实际能够分辨的形状。
- 假定同一天体表面反照率均匀，G、BP、RP、V 共用同一几何反照率，采用朗伯散射。未模拟分波段反照率、地形、云层或表面纹理。各光源的波段通量可不同，反射光的颜色不能用于反推表面材质。大盘面的长曝光仍逐时刻累积总通量，盘面形状按连续时间段选取代表时刻渲染，快速移动的食边或阴影可能出现离散痕迹。已有 FITS 原样保留。

### 复跑对照

在项目根目录运行以下命令。实验直接调用模拟器生成 2048 × 2048 的 G 波段 FITS，无需数据库。选择空输出目录以免覆盖同名样例。

```sh
ASTRO_PHASE_DIR=target/phase-examples mvn -Dtest=ReflectedImageTest test
```

实验固定卫星半径 1,737 km、距离 384,400 km、单光源距离 1 AU，使用 100 mm 口径、2° 视场、1 秒曝光，关闭噪声和大气展宽。相位角分别取 0°、60°、90°、135°、180°，另有反向照明的半相和带局部阴影的 30° 样例。在无遮挡时，半相亮面约占半个圆盘，按朗伯模型积分的总通量约为满相的 31.83%。在独立数据库上运行完整测试还会生成从地球观测月球的 `lunar-exposure.fits`。

## 视频回放

图像局的开场在「本局规则」后用一页介绍图像观测原理。有曝光时配上本局第一张图，标明波段、曝光时间和视场边长。未拍摄图像时沿用开场天球。旁白只在开启随机测光误差且误差幅度大于零时介绍光子和读出噪声。

每次成功的图像曝光在思路和理由之后增加一个分镜，旁白说明波段与曝光时间，画面至少保留 4 秒。合片使用玩家的运行编号和个人步号读取存档，画面同时显示整局步号。生成视频不触发新曝光，也不会修改原 FITS。已有视频需要重新生成才会出现新分镜。

- 逐帧读取原 FITS 并校验 SHA-256。画面使用主数组，按 FITS 的左下角原点显示完整视场。缩小至 720 × 720 时，每个输出像素保留对应区域内最大的正有限通量，让小星点在视频里仍然可见。NaN、正负无穷、零和负值均按黑色处理，不参与峰值计算。饱和像素数量取自原帧。
- 白点 W 为本帧峰值，每像素读出噪声为 σ = RDNOISE × JYPERE，单位为 Jy。黑点 B = max(3σ, W / 1000)。F ≤ B 显示黑色，F ≥ W 显示白色，中间灰度为 255 × ln(F / B) / ln(W / B)。若 W ≤ B，整幅图为黑色，画面会注明没有超过显示下限的像素。
- 每帧独立定标灰度，标尺从左到右列出黑点、几何平均值和白点。跨帧测光请使用原 FITS，视频缩图无法保留线性通量。

## 存储及验证

数据库结构 7 新增 `observatory_image`，以运行、步骤和块号为主键。每个块最大 1 MiB，和步骤、费用、轮次索引在同一事务内提交。单帧 20,980,800 字节，1,000 帧的 FITS 载荷约 19.54 GiB，另需数据库索引、日志及备份空间。录像、审计包和原图是不同的数据，删除本地下载不会删除服务器端原图。

在独立测试库按 [README](../README.md) 运行数据库测试。可设置环境变量 `ASTRO_TEST_FITS` 为测试输出路径，ImageApiTest 会写入经鉴权下载的曝光，便于独立验证。只在测试环境设置此变量。
