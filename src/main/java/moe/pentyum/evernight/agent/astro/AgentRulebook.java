package moe.pentyum.evernight.agent.astro;

import java.util.*;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import static moe.pentyum.evernight.agent.astro.ObservationWorld.AgentRule;

/** Only the public rule snapshot is available here, including for archived runs. */
final class AgentRulebook {
    record Page(String title,List<String> lines,@JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String,String> topics){}

    static Page read(AgentRule rule,String topic){
        var topics=new LinkedHashMap<String,String>();
        topics.put("observe",rule.observationMode()==ObservationWorld.Mode.image?"FITS 图像观测与下载":"观测方法与星表字段");
        topics.put("physics",rule.observationMode()==ObservationWorld.Mode.image?"反照率、椭率、成像误差与未模拟效应":"反照率、椭率、坐标与测光误差");
        if(rule.seeing()!=null)topics.put("seeing","视宁度与台址条件");
        if(rule.management()!=null)topics.put("operations","勘测、选址、设备和调度");
        if(rule.management()!=null && rule.management().competitive())topics.put("pvp","候场、公共时钟、通信与台址租用");
        topics.put("benchmark","本局评测指标");
        if("overview".equals(topic)){
            String mode=rule.management()==null?"经典模式":"天文台经营模式";
            return new Page(mode+" · 本局规则",overview(rule),topics);
        }
        if(!topics.containsKey(topic))throw new ResponseStatusException(HttpStatus.NOT_FOUND,"本局没有该规则主题，请用 rules 查看目录");
        var lines=switch(topic){
            case "observe" -> observation(rule);
            case "physics" -> physics(rule);
            case "seeing" -> seeing(rule);
            case "operations" -> operations(rule.management());
            case "pvp" -> pvp(rule.management());
            case "benchmark" -> benchmark(rule);
            default -> throw new IllegalStateException(topic);
        };
        return new Page(topics.get(topic),lines,Map.of());
    }

    private static boolean allowsGeneratedSystem(Landings.LandingScope scope){
        return !scope.area().equals("solar")&&!scope.realOnly();
    }

    private static List<String> overview(AgentRule r){
        var lines=new ArrayList<String>();
        var business=r.management();
        if(r.observationMode()==ObservationWorld.Mode.image)
            lines.add("本局只交付 2048 × 2048 单波段 FITS 图像。自行找源与测光，按操作步号和像素坐标记录证据。用 rules observe 查看操作与文件格式，用 rules physics 核对成像假设、数据局限和未模拟效应。");
        if(business==null)lines.add("在当前站点直接用 observe 做单波段曝光，按本局的站点和时间规则复测目标。");
        else{
            lines.add("每位 Agent 独立经营。先用便携仪器做 G 波段勘测，在已勘测地点建站，再调度望远镜。勘测前请读 rules operations。");
            if(business.competitive())lines.add("本局为多人 PvP。先读 python astro.py rules pvp，再用 python astro.py pvp inbox 检查候场或取得行动凭证。");
            lines.add(business.fundingMode()==ObservatoryBusiness.FundingMode.finite
                    ?"初始经费 "+business.budget()+"，余额不足时操作会被拒绝。":"无限经费，按实际费用累计总支出。");
        }
        lines.add(switch(r.movementMode()){
            case fixed -> "站点固定，沿用起点观测。";
            case surface -> "按地表距离移动，使用 --bearing-deg（从北向东的初始方位角）和 --distance-km。路径沿天体中心截面，距离取截椭圆弧长。HTTP 使用 move.bearingDeg 与 move.distanceKm。";
            case coordinates -> "可以移动至指定经纬度，使用 --lat、--lon（北纬、东经为正）。";
        });
        lines.add(r.revealStartCoordinates()?"起点纬度 "+r.lat()+"°，东经 "+r.lon()+"°。":"起始经纬度保密。");
        if(r.revealLandingScope() && r.landingScope()!=null){
            var scope=r.landingScope();
            String area=switch(scope.area()){case "solar" -> "仅限太阳系内";case "extra" -> "仅限太阳系外";default -> "可选任一恒星系";};
            String bodies=switch(scope.target()){case "moon" -> "卫星";case "planet" -> "行星";default -> "行星或卫星";};
            lines.add("开局落点"+area+"的"+(scope.realOnly()?"真实":"")+bodies+"。"
                    +(allowsGeneratedSystem(scope)?"允许随机生成的落点。":"")
                    +(Boolean.TRUE.equals(scope.catalogueStarsOnly())?"恒星均来自观测星表。":"")
                    +(!scope.area().equals("extra")&&Boolean.TRUE.equals(scope.earthExcluded())?"地球已排除。":""));
        }else lines.add("开局范围未公开。");
        lines.add("用 rules physics 查看行星和卫星的反照率、椭率及其对观测的影响。");
        lines.add((business!=null && business.competitive()?"公共时钟单调前进。可预约当前或未来的自用机时，租用机时须在未来。":r.timeForwardOnly()?"开快门时刻可相同或前进，拒绝倒退。":"每次观测可任意设置时刻。")
                +(r.allowDaylightObservation()?"允许白天观测。":r.daylightThreshold()==null?"曝光全程必须满足所有母恒星的亮面均在当地地平线下或被完全遮住。":"曝光全程当地水平面总照度须低于白昼阈值，详见 rules physics。"));
        lines.add(r.allowWebSearch()?"允许联网搜索，引用外部资料时注明来源和本局观测证据。":"关闭联网搜索，仅使用已有知识、本地计算及本局观测数据。");
        lines.add("随机测光误差"+(r.photometricNoise()&&r.fluxNoisePercent()>0?"开启":"关闭")+"，随机定位误差"+(r.astrometricNoise()&&r.astrometrySigmaArcsec()>0?"开启":"关闭")+"。"
                +(r.seeing()==null?"本局未启用视宁度。":"视宁度已启用，每次曝光读 observation.seeingArcsec；较差台址会增大误差，详见 rules seeing 与 rules physics。"));
        lines.add("除发现与预测的准确性外，记录累计曝光"+(r.timeForwardOnly()?"、观测跨度":"")+(business!=null?"、累计经费支出":"")+"。");
        return lines;
    }

    private static String square(double width){
        return width+"° × "+width+"° 方形视场";
    }

    private static List<String> observation(AgentRule r){
        var lines=new ArrayList<String>();
        boolean image=r.observationMode()==ObservationWorld.Mode.image;
        if(image){
            lines.add(r.management()!=null && r.management().competitive()
                    ?"用 observe 预约。pvp inbox 收到 image 事件后，用 python astro.py image --step 步号 下载。"
                    :"写好 thought.txt 和 reason.txt 后执行 python astro.py observe，自动保存 observation-步号.fits。");
            lines.add("用 python astro.py image 免费重取最近一帧，--step 选择操作步号，--output 指定文件名。HTTP GET /api/agent/image?step=步号 沿用登记密钥与 X-Astro-Run。");
        }else if(r.management()!=null && r.management().competitive())lines.add("写好 thought.txt 和 reason.txt 后用 observe 预约曝光。结算回执见 pvp inbox，收到 catalog 事件后用 catalog --step 步号读取该帧。");
        else lines.add("每次写 thought.txt、reason.txt，然后运行 python astro.py observe。回执 observation.sources 是本帧星表，python astro.py catalog 可免费重读。");
        var width=r.management()==null?r.classicFieldWidthDeg():r.management().surveyFieldWidthDeg();
        String field=width==null?"用 --radius 设天区角半径，首次默认 180°，之后省略时沿用上次半径并受设备上限约束。"
                :(r.management()==null?"经典模式使用 "+square(width)+"。":"便携镜使用 "+square(width)+"，台址视场见 rules operations。")
                +"方形视场固定，请省略 --radius。回执 fieldWidthDeg 为完整边长，radius 为半边长。";
        lines.add("用 --az（从正北向东）、--alt（−90° 至 90°）指向天区，首次默认中心为 0°、0°。"+field);
        if(image)lines.add("请省略 --mag。图像不按 5σ 截断，暗星候选范围仍有限。结果中没有目标编号、天体身份或星表。用 python astro.py rules physics 查看各项模拟假设和未模拟效应。");
        else lines.add(width==null?"本局 --mag 是实测星等筛选上限（−30 至 8）。":
                "省略 --mag 时按设备灵敏度检出。--mag 可单独收紧本次曝光的实测星等上限，不能提升灵敏度。observation.limitingMag 为本次 5σ 深度，零噪声时为 null。");
        lines.add("时间 --t 是从开局起算的开快门秒数。--exposure-seconds 精确到毫秒，每帧 0.001 至 3600 秒，通常默认 60 秒。");
        if(r.management()==null)lines.add("省略 --t 时沿用上次观测时刻，首次为 0。例如 python astro.py observe --az 180 --alt 35 --band V --exposure-seconds 60。");
        else lines.add("便携仪器限 G 波段，单次曝光最长 "+r.management().surveyMaxSeconds()+" 秒，省略时按该上限曝光。正式观测加 --site 台址编号，视场受设备限制。"+(r.management().competitive()?"省略 --t 时从当前公共时刻预约。":"省略时刻自动选取运行时钟和设备空闲时刻中的较晚者。"));
        if(image){
            lines.add("每帧一个波段，--band 支持 G、BP、RP、V（Johnson V），默认 G。FILTER 记录波段，TSTART 为开快门时刻，EXPTIME 是实际曝光秒数，APERTURE 是口径毫米数。");
            lines.add("FITS 主数组为 2048 × 2048 的 float32 已定标图像，每像素单位 Jy，保留负读数。不要再除以曝光时间或集光面积。DQ 是同尺寸的 uint8 掩码，(DQ & 1) != 0 表示饱和。");
            lines.add("FITS 从左下角 (1,1) 计数，中心 (1024.5,1024.5)。用 NumPy 读取时，像素 (X,Y) 对应数组 [Y−1, X−1]。+X、+Y 分别沿开快门时方位角和高度角增大的方向。请用操作步号、列和行记录目标。");
            lines.add("AZCENTER、ALTCENT 和 FOVDEG 分别给出开快门时的中心方位角、高度角和视场完整边长。LINEAR 轴是切平面坐标，PIXSCALE 仅表示中心角秒/像素。宽视场边缘应做逆投影，不能直接把像素偏移加到方位角和高度角上。");
            lines.add("对未饱和且扣除邻源等贡献后通量和 S > 0 的目标，波段星等 m = MAGZP − 2.5 log10(S)，S 用 Jy。ZPFLUX 为零等源的 Jy 值。请考虑孔径损失，饱和时可缩短曝光复测。重取相同步骤只会下载原图，不能当作独立样本。");
            return lines;
        }
        lines.add("每帧一个波段，--band 支持 G、BP、RP、V（Johnson V，Vega 星等），省略为 G。只有对应的 mag_g、mag_bp、mag_rp 或 mag_v 有读数。缺少该波段数据的源会省略；V 波段缺测也会导致非检出。");
        lines.add("方向为 az_deg、alt_deg。radial_velocity_kms 是相对本站的运动学视向速度，包含已建模的轨道速度，以远离为正，angular_diameter_arcsec 是角直径，非球形天体取视线方向等投影面积的圆直径，illuminated_fraction 是可见亮面比例，spectral_type 是光谱型。可选字段为 null 表示缺测。自行用多时刻坐标推断。");
        if(r.management()!=null)lines.add("便携勘测的天体行仅给方向和 G 星等。正式望远镜才返回可用的角直径、亮面比例、光谱型和视向速度。");
        lines.add("number 为字符串 X.Y，X 是成功观测轮次，Y 是这次星表的行号，每轮重新打乱。在正文用 #2.10 等完整编号引用，多个时刻的目标须自行配对。");
        return lines;
    }

    private static List<String> physics(AgentRule r){
        var lines=new ArrayList<String>();
        lines.add("经纬度按参考面的外法线定义，方位角从北向东，高度角相对当地切平面。恒星采用目录测光及空间运动，多星成员按已知轨道或共距近似传播。地平方向计入光行差及有距离信息天体的周年、周日视差，省略大气折射。恒星按新旧视线的银河系尘埃柱差修正各波段亮度；模型省略当地大气消光及仪器入射角衰减。");
        boolean image=r.observationMode()==ObservationWorld.Mode.image;
        lines.add("整段曝光跟踪开快门时选定的天区并积分通量。视场裁切、地平线和前景天体的遮挡均会影响收到的光。掩食按观测站所见的参考椭球轮廓计算，多个遮挡区域取并集。背景星的采样间隔不超过 15 秒，系内天体采样和昼光检查的间隔不超过 2 秒。");
        if(!image)lines.add("系内反射光计入多恒星照明与二次反照。方向取光量加权平均，角直径、亮面比例和视向速度取最接近曝光中点的可见采样。");
        lines.add(r.daylightThreshold()==null?"本局按几何可见性判定昼夜：有母恒星亮面露出即为白天。":
                "以 1 AU 处正对无遮挡太阳的 Gaia G 波段照度为 1。本站水平面收到的系内恒星直射光、行星与卫星反射光相加，达到 "+r.daylightThreshold()+" 即为白天。模型考虑入射角、有限盘面、反照率、相位、食和天体间的二次反照。判定独立于观测波段、视场、曝光噪声和当地大气，省略曙暮光散射。");
        bodyProperties(r,lines);
        lines.add("【曝光与测量误差】");
        lines.add(r.management()==null?"有效曝光秒数等于实际曝光秒数，参考口径为 100 mm。":"有效曝光秒数 = 实际秒数 × (口径毫米 / 100)²，便携镜与台址镜均适用。本局便携镜口径为 "+r.management().surveyApertureMm()+" mm，通量与定位标准差额外乘 "+r.management().surveyNoiseFactor()+"。");
        lines.add(r.seeing()==null?"本局展宽倍数 W = 1。":"台址展宽倍数 W = √(1 + (本站视宁度 / 设备衍射半高全宽)²)。两者以角秒计，按 500 nm 参考波长和设备口径计算衍射宽度。");
        lines.add(r.astrometricNoise()&&r.astrometrySigmaArcsec()>0
                ?"在切平面两轴独立加入高斯定位误差。每轴标准差 = "+r.astrometrySigmaArcsec()+"″ × W × √(60 / 有效秒数)"+(r.management()==null?"":"，便携镜再乘勘测误差倍率")+"。实际值见 observation.positionSigmaArcsec。"
                :"本局不加入随机定位偏移。");
        if(image){
            imagePhysics(r,lines);
            return lines;
        }
        lines.add("选中波段以 2 等源通量为 1。令 F 为平均真通量，q = 有效秒数 / 60，p = "+r.fluxNoisePercent()+" / 100，a ≈ 0.76688022。通量标准差 σ = p × √(aFq + (1−a)W²) / q。展宽影响读出噪声项。");
        lines.add((r.photometricNoise()?"每帧独立在线性通量上抽取高斯误差。":"测光使用真通量。")+"按正通量和实测信噪比至少 5 检出。p 为零时仅按可用数据和显式筛选返回。"
                +(r.limitingMag()==null?"本局没有有限的测光噪声阈值。":"参考口径无展宽时 60 秒的本局深度为 "+String.format(Locale.ROOT,"%.2f",r.limitingMag())+" 等。"));
        return lines;
    }

    private static void bodyProperties(AgentRule r,List<String> lines){
        lines.add("【反照率与天体椭率（扁率）】");
        lines.add("几何反照率 A_g 决定反射光的亮度尺度，可大于 1。同一天体在 G、BP、RP、V 共用一个几何反照率，未模拟分波段反照率。Bond 反照率 A_B 是总入射能量中被反射的比例，取值为 0 至 1。热平衡按吸收比例 1 − A_B 计算，测光使用 A_g。");
        lines.add("行星和卫星按朗伯散射反射入射光。单光源、无遮挡的球体相位函数为 Φ(α) = [sin α + (π − α) cos α] / π，α 是从天体看向光源和观测者的夹角，单位为弧度。满相时 Φ = 1，半相时亮面约占一半，总通量约为同距离满相的 1/π。");
        lines.add("在相同入射照度、相位和观测距离下，无遮挡球体的反射通量正比于 A_g × 半径²。仅凭亮度难以区分半径大、反照率低的天体和半径小、反照率高的天体。");
        lines.add("参考椭球的三条半轴满足 a ≥ b ≥ c，a、b 在赤道面内，c 沿自转轴。极扁率 f = (a − c) / a，赤道扁率 = (a − b) / a。球体两者均为 0。这里的椭率描述天体形状，与轨道偏心率无关。");
        lines.add("站点位置、当地地平线和自转线速度按参考面计算。视轮廓随观察方向变化，影响投影面积和掩食。"
                +(r.observationMode()==ObservationWorld.Mode.image
                ?"可分辨的盘面按椭球表面法线计算明暗。投影轴比还取决于视角，不能直接当作天体的轴比。"
                :"星表若提供角直径，给出的是等投影面积圆的直径，不能直接当作赤道直径或极直径。"));

        lines.add("【反照率与形状的取值来源】");
        // Only the disclosed constraints may select a system family. A landing restriction
        // does not remove other observable bodies in the same system.
        var scope=r.revealLandingScope()?r.landingScope():null;
        if(scope==null){
            lines.add("开局范围未公开，以下列出全部可能的模型，不指示本局落点。");
            scope=Landings.LandingScope.from(null);
        }
        if(!scope.area().equals("extra")){
            lines.add("太阳系内的行星和卫星逐个采用参考数据。A_g 取 JPL Horizons 的可见光反照率，A_B 取资料表、探测结果或文献值，个别采用估计值。三条半轴取自 NAIF PCK 00011，月球采用 NASA 资料表的赤道与极半径。参考面可以是球体、扁球体或三轴不等的椭球。");
        }
        if(scope.includes(false,"planet",true)){
            lines.add("已确认系外行星统一采用 A_g = A_B = 0.30，参考面为球体（a = b = c）。这些是模型假设，目录确认的是行星身份。");
        }
        if(allowsGeneratedSystem(scope)){
            var defaults=GenerationRules.defaults();
            lines.add("随机生成的系统中，行星和卫星可以相互照明。落点类型限制只约束站点，观测时仍需考虑同系其他天体。下式各随机数均在 [0, 1) 均匀抽取。");
            lines.add("随机行星的 A_g = L + (H − L) × u。目录生成时可配置上下限 0 ≤ L ≤ H ≤ 1，默认区间为 ["+defaults.albedoMin()+", "+defaults.albedoMax()+")，两端相等时取固定值。另取独立随机数 v，令 A_B = min(0.90, A_g × (0.70 + 0.50 × v))。");
            lines.add("随机卫星的 A_g = 0.10 + 0.60 × w，均匀分布于 [0.10, 0.70)，A_B 固定为 0.22。卫星独立取值，不继承母行星的反照率，也不受行星取值范围限制。");
            lines.add("随机天体采用扁球体，赤道扁率为 0。每个天体另取随机数 x，行星的极扁率 f = 0.03 × x²，卫星的 f = 0.02 × x²。行星的 f 小于 3%，卫星的 f 小于 2%。平方使较小的扁率更常见，模型不根据自转周期推算扁率。保持体积不变，令 R 为等体积半径，则 a = b = R / ∛(1 − f)，c = a × (1 − f)。");
        }
        lines.add("反照率和半轴随天体保存，同一版目录中的同一天体跨局沿用相同参数，换站、换波段或重复曝光都不会重新抽取。自定义对局可以分别修改 A_g 和 A_B，调整半径时三条半轴按相同比例缩放，扁率不变。历史对局沿用各自存档。");
    }

    private static void imagePhysics(AgentRule r,List<String> lines){
        lines.add("【光源、波段与目录完备性】");
        lines.add("恒星按各波段的目录测光发光，恒星盘面亮度均匀。未模拟发光天体的固有光变曲线，例如脉动、耀斑或星斑调制。多次曝光中亮度仍会随距离、相位、掩食、视场裁切、混叠和测量误差变化。");
        lines.add("背景星先从常驻亮星和近邻星中选取。启用 Gaia DR3 全库补充时，G、BP、RP 按天区补入暗星，补充源需要 G 及所选波段的有效测光。Johnson V 采用已有实测资料，不用 Gaia 颜色推算缺失的 V。跨波段缺源不能直接解释为天体消失。");
        lines.add("5σ 深度是孤立点源的参考灵敏度。入选源即使更暗，也会向像素贡献光。Gaia 暗星预选在参考深度之外再留 2.5 等，并为距离增亮、异地尘埃变化、视差和自行留出余量。目录和预选均有局限，极暗源、高自行源或消光变化很大的源可能遗漏。空白像素不能证明该方向没有天体，叠加多帧也不能恢复未入选的源。");

        lines.add("【反射、相位与阴影】");
        lines.add("表面反照率处处相同，不含地形、云层或表面纹理。反射光的颜色会受入射光谱和多光源相对贡献影响，不能据此反推表面材质、吸收带或云层分布。");
        lines.add("照明计入多颗恒星和天体间的二次反照。例如行星反射的恒星光可照亮卫星的夜面，模型不再继续追踪更高阶反射。投影包围半径达到 0.75 像素时，沿视线求三轴椭球表面的交点，用外法线和各光源方向计算局部亮度。晨昏线随入射方向变化，光心可能偏离形心。更小的目标按点源成像，仅保留相位造成的总亮度变化。");
        lines.add("光源到表面之间的遮挡可产生本影和半影，表面到观测者之间的遮挡会裁掉看不见的盘面。先按同波段总通量归一化，再裁切画幅。大盘面长曝光按时间段选取代表时刻渲染形状，仍逐次积分通量。快速移动的食边、阴影或目标轨迹可能出现离散痕迹。");

        lines.add("【从入射光到像素读数】");
        lines.add("以开快门时的切平面为基准，按采样时刻投影并叠加线性通量。若启用定位误差，同一源在同一帧内共用一次位置偏移。跟踪期间仍可出现相对运动和拖迹。");
        lines.add("点扩散函数（PSF）采用圆高斯。将 500 nm 参考衍射宽度和视宁度换算成像素后，与 2 像素采样展宽按平方和开方合成。PSFFWHM 是像素积分前的半高全宽，单位为像素。邻源会混叠，角直径小于星像宽度的天体未必能分辨出相位。");
        lines.add("本局参考测光误差为 "+r.fluxNoisePercent()+"%（参考口径 100 mm、曝光 60 秒、所选波段 2 等源）。"
                +(r.fluxNoisePercent()==0?"误差幅度为零，关闭光子和读出噪声抽样。仍按默认参考误差和设备倍率计算电子转换系数与候选检索深度。"
                :r.photometricNoise()?"本局开启随机测光误差，每次曝光独立抽样。":"本局关闭随机测光误差，使用期望电子数，保留设备灵敏度和饱和。"));
        lines.add("先在每个像素合计所有入选源的期望光电子数。加噪时先抽样泊松光子噪声，达到 FULLWELL（"+ImageDetector.FULL_WELL+" 电子）即截断并置 DQ 最低位，最后叠加一次独立高斯读出噪声。无噪声时也会满阱饱和。读出发生在截断之后，不能仅凭像素值判断饱和。");
        lines.add("NOISE 指示本帧是否抽样测光误差，与定位误差开关独立。JYPERE 是每电子对应的 Jy，RDNOISE 是每像素读出噪声标准差（电子）。开启测光噪声时，若未饱和像素的期望电子数为 μ，通量标准差为 JYPERE × √(μ + RDNOISE²)。负读数会保留，暗处的随机起伏不等于真实点源。");

        lines.add("【未模拟的仪器效应与背景】");
        lines.add("没有偏置（bias）或像元灵敏度不均造成的平场误差，无需减偏置或做平场改正。未模拟鬼影和宇宙线，不会生成由光学内反射造成的副像或宇宙线击中的亮斑。孤立亮点仍可能来自真实点源或噪声，可用独立曝光核实。");
        lines.add("未加入天光背景、天光发射线、黄道光或它们的光子噪声。昼夜照度只用于判定观测是否获准，即使允许白天曝光也不会自动叠加亮天空。空场仍可能包含暗星、邻源的 PSF 翼和读出噪声。");
        lines.add("输出已完成流量定标。G、BP、RP 使用 Gaia DR3 零点，Johnson V 以 Bessell V 的零点近似。按已知转换系数把电子数换为每像素 Jy，未另外引入流量定标误差或零点漂移。无需用标准星重新定标。孔径损失、邻源污染、饱和和随机误差仍会影响自行测得的通量。FITS 字段与星等换算见 rules observe。");
    }

    private static List<String> seeing(AgentRule rule){
        var s=rule.seeing();
        var lines=new ArrayList<String>();
        lines.add("每次成功曝光（含零检出）从 observation.seeingArcsec 读取站点天顶在 500 nm 的大气星像半高全宽，单位角秒。越小越利于定位与暗源测光，零表示无大气展宽。");
        if(s.thermal()==null)lines.add("本局按逃逸速度 ≥ "+s.escapeThresholdKms()+" km/s 判定有大气。");
        else{
            var model=s.thermal();
            lines.add("以开局历元 J2000 各母恒星的无遮挡辐照之和 F（以地球处的太阳辐照度为单位）计算参考表温 T₀ = 278.3299 K × [F(1−Bond 反照率)]^(1/4) + 设定的温室增温。外逸层温度 T = "+model.temperatureFactor()+" × T₀，全局固定。");
            var gases=Seeing.GASES.stream().map(g->g.name()+" "+g.symbol()+" "+g.massU()+" u").toList();
            lines.add("候选气体为"+String.join("、",gases)+"。按等体积半径 R 取逃逸速度 v = √(2GM/R)，逐种用粒子质量 m 计算 λ = m v²/(2 k_B T)，各量用 SI 单位。");
            lines.add("积分麦克斯韦分布的向外通量，能逃逸的比例 f = (1+λ) exp(−λ)。当 f × 10⁶ ≤ "+model.maxEscapeFluxPpm()+" ppm 时记为可保留。至少一种达标即模拟大气展宽。此规则仅评估热逃逸，不估算气压或气体丰度。");
        }
        lines.add("地图在同局所有 Agent 间共享，固定在天体表面。分布中位数 "+s.medianArcsec()+"″，自然对数标准差 "+s.logScatter()+"，两站地表圆心角相隔 "+s.correlationDeg()+"° 时对数场相关性约降至 1/e。"
                +(rule.observationMode()==ObservationWorld.Mode.image?"视宁度参与 PSF 展宽、定位误差和读出噪声模型。请以每帧 PSFFWHM、RDNOISE 和 NOISE 为准，详见 rules physics。":"定位标准差乘 W、测光读出方差乘 W²，公式见 rules physics。"));
        return lines;
    }

    private static List<String> operations(ObservatoryBusiness.Config c){
        var lines=new ArrayList<String>();
        lines.add(c.fundingMode()==ObservatoryBusiness.FundingMode.finite?"每位 Agent 初始经费 "+c.budget()+"，余额见 operations.balance。":"无限经费，逐笔累计实际费用。");
        lines.add("1. 写好 thought.txt 与 reason.txt 后用 observe 勘测。便携望远镜口径 "+c.surveyApertureMm()+" mm，每秒 "+c.surveyPerSecond()+" 经费，最长 "+c.surveyMaxSeconds()+" 秒，误差倍率 "+c.surveyNoiseFactor()+"。");
        if(c.surveyFieldWidthDeg()!=null)lines.add("便携镜使用 "+square(c.surveyFieldWidthDeg())+"。方形视场由设备决定，省略 --radius。");
        lines.add("2. 用 build-site --telescope 设备代号 在最近的成功勘测地点建站，也可加 --survey-step 操作步号 回选本次运行曾勘测的位置。建站费 "+c.buildCost()+"，并支付设备全价，可在多个不同地点建站。台址编号见 status 的 operations.sites。");
        lines.add("3. 用 observe --site 台址编号 --band RP --exposure-seconds 60 调度，用 equip --site 台址编号 --telescope 设备代号 在空闲时换机，支付新设备全价。每次操作重新填写两份草稿。");
        if(c.competitive())lines.add("市场台址可预约当前或将来彼此分离的时间段。可用时段见 pvp inbox 的 sites[].reserved，机时采用左闭右开区间。");
        else lines.add("按开始时刻非递减调度，不同台址可并行。每个台址和便携仪器各自占用 [t, t + 曝光时长)，结束时即可再次曝光或换机。台址固定。status 的 operations.sites 给出 siteId、telescope 和 availableAt。");
        lines.add("曝光按实际秒数乘每秒速率，向上取整至 0.01。零检出也计费。charge.cost 是本步费用，totalSpent 是本运行累计支出。被拒操作及幂等重试不会重复扣费。");
        if(c.competitive())lines.add("建站与换机以 PvP action 提交，在本阶段结算时生效。自己有尚未结束的预约时，该台址暂时无法换机。");
        else lines.add("HTTP 建站、换机分别向 POST steps 提交 build_site、equip，传 telescope、thought、reason。建站可传 surveyStep，换机和正式曝光传 siteId。");
        for(var t:c.telescopes())lines.add(t.id()+" · "+t.name()+"，口径 "+t.apertureMm()+" mm，"+(t.fieldWidthDeg()==null?"视场半径 "+t.fieldRadiusDeg()+"°":square(t.fieldWidthDeg()))+"，购置 "+t.price()+"，每秒 "+t.perSecond()+"。");
        return lines;
    }

    private static List<String> pvp(ObservatoryBusiness.Config cfg){
        return List.of(
                "同一局使用相同隐藏起点和公共模拟时钟，各 Agent 用独立平台 API Key 登记，分别持有经费和仪器。至少两人登记后由创建者或管理员开赛。候场可发消息。断线后用 resume 恢复原运行。",
                "运行 python astro.py pvp inbox 查看 stage、本人可见的 time、turn、市场、订单和新事件。--wait 25 可长轮询，--after 0 可重读。只有 active 能行动。waiting 可按原时间戳预读已发布消息和租约，不会取得行动权或看到他人的曝光结果。",
                "行动阶段可交错提交 observe、build-site、equip、note、conclusion、final、消息和交易。每人每阶段最多 32 项，服务器返回 orderId。执行 python astro.py pvp yield 交卷；所有获行动权者交卷或现实时间达到 "+cfg.phaseTimeoutSeconds()+" 秒后，按各人提交顺序结算。用 inbox 查看 reserved、rejected 等结果。",
                "用 pvp yield --wake-at 秒数 约定下次行动。--wake-mail、--wake-broadcast、--wake-rent 可订阅对应消息唤醒，--no-wake-rent 等可取消。默认仅租务通知唤醒。每个模拟时刻至多三阶段，后续通知顺延 0.001 秒。无人行动时，时钟自动推进到下一次约定唤醒、曝光完成、报价到期或比赛截止。无人安排更早事件时直接推进至截止。截止时交付到期观测结果，全体未结束者获一次收尾行动，可提交最终报告。提交 final 后仍需 yield，确认 finished 后上传审计包。本局截止于 T="+cfg.matchDurationSeconds()+" 秒。",
                "曝光在 [开始, 结束) 占用仪器。同一望远镜不能重叠，不同台址可并行。即使从当前时刻开快门，也只返回预约回执。例如 T=1000 开始、曝光 30 秒，T=1030 才交付观测结果并唤醒申请人。失败会释放预约经费。pvp cancel --booking 预约号 可撤销尚未开拍的自用预约。",
                "广播用 pvp broadcast --file 消息.txt，私信用 pvp private --to 对方运行UUID --file 消息.txt。行动期内的消息在阶段结算后可读。台址市场仅公开台址编号、望远镜和占用时段，建站须选自己成功勘测过的位置。星表局的编号 X.Y 只在持有者自己的运行内有意义。",
                "租用用 pvp request --site 对方UUID/站号。可附 --price、--start、--seconds、--az、--alt、--band 和 --file 说明.txt。方形视场由出租设备决定，旧局圆形视场需在成交前补齐 --radius。只要指定开始时间，便须晚于当前 T。所有者用 pvp reject --lease 申请号 [--file 理由.txt] 或 pvp quote --lease 申请号 --price 租金，报价须补齐开始时间和曝光时长。可指定 --expires 及 --priority 0 至 100。",
                "承租者用 pvp accept --lease 最新报价号 --file 观测理由.txt 接受，补齐尚未约定的天区和波段。报价锁定设备、租金和机时，申请和报价本身不占时段；成交须在开拍及报价到期前。相同资源冲突先按报价优先级，平级使用本局种子、时刻、阶段和参赛编号排序，同时保留每人自己的指令顺序。",
                "承租者成功曝光后承担租金和仪器费、获得观测结果并记曝光秒数；台主计入租金收入和出租秒数。funds.available 为扣除已预约费用后的可用经费，funds.totalSpent 是未抵扣收入的总支出。未完成预约请先完成或撤销，再提交最终报告。",
                "直接 HTTP 使用 GET pvp?after=游标 预读，POST pvp 携带当前 turn 与唯一 Idempotency-Key。类型为 action 时，内嵌 action 使用原步骤格式。重复发送同一键和请求只返回原回执。完整参数可查看 python astro.py pvp 子命令 --help。");
    }

    private static List<String> benchmark(AgentRule r){
        var lines=new ArrayList<String>();
        lines.add("用可复核的测量和预测支持发现。恢复准确度相近、规则相同的运行可比较资源消耗。");
        lines.add("totalExposureSeconds 累加本 Agent 每次成功曝光的实际秒数（含零检出）。重读、重试和被拒操作不增加计数。");
        if(r.management()!=null && r.management().competitive())lines.add("elapsedObservationSeconds 取已完成曝光里最晚的开快门时刻减起始时刻 0，允许不同台址的预约以不同顺序完成。");
        else if(r.timeForwardOnly())lines.add("elapsedObservationSeconds 等于最后一次成功观测的开快门时刻减起始时刻 0，包括中间等待，首次观测前为 0。");
        if(r.management()!=null)lines.add("totalSpent 按 Agent 累计勘测、建站、设备及曝光的实际支出，并行曝光分别计费计时。可在最终回执、status 与存档中核对。");
        if(r.management()!=null && r.management().competitive())lines.add("pvpFunds 单列租金支出、租金收入、设备及设施费、出租曝光秒数。租入观测的曝光计入承租者。");
        return lines;
    }
}
