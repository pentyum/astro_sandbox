package moe.pentyum.evernight.agent.astro;

import java.util.*;
import moe.pentyum.evernight.agent.interaction.RuleSchema;
import moe.pentyum.evernight.agent.interaction.RuleSchema.Field;

/** The form and the immutable settings of a new match use the same definitions. */
final class ObservationRules {
    record NumberParameter(String key,String label,double defaultValue,double min,double max) {
        double resolve(Double value){
            if(value==null)return defaultValue;
            Validation.range(value,min,max,label);
            return value;
        }
    }
    static final NumberParameter FLUX_SIGMA = new NumberParameter(
            "fluxNoisePercent","60 秒曝光时 2 等源的通量相对标准差 / %",1,0,100);
    static final NumberParameter POSITION_SIGMA=new NumberParameter("astrometrySigmaArcsec","参考定位误差 / 角秒（每轴，60 秒）",1,0,60);
    static final NumberParameter SEEING_LENGTH=new NumberParameter("seeingCorrelationDeg","地表相关长度 / 圆心角（度）",10,.1,180);
    static final NumberParameter SEEING_MEDIAN=new NumberParameter("seeingMedianArcsec","视宁度分布中位数 / 角秒",1.5,.05,20);
    static final NumberParameter SEEING_SCATTER=new NumberParameter("seeingLogScatter","视宁度自然对数的标准差",.4,0,1.5);
    static final NumberParameter EXOBASE_FACTOR=new NumberParameter("seeingTemperatureFactor","外逸层温度 / 参考表温（倍）",4,1,100);
    static final NumberParameter ESCAPE_PPM=new NumberParameter("seeingMaxEscapeFluxPpm","可保留气体的逃逸通量占比上限 / ppm",1,.000001,100000);
    record Control(String label, Field<?> field, Map<String,String> choiceLabels, String hint, NumberParameter parameter,
                   List<NumberParameter> extraParameters) {
        Control(String label,Field<?> field,Map<String,String> choices,String hint,NumberParameter parameter){
            this(label,field,choices,hint,parameter,List.of());
        }
        @com.fasterxml.jackson.annotation.JsonProperty public boolean classicOnly(){
            return switch(field.key()){
                case "movementMode","revealStartCoordinates","timeForwardOnly","allowDaylightObservation" -> true;
                default -> false;
            };
        }
    }
    static final List<Control> CONTROLS = List.of(
        new Control("对局模式",Field.choice("gameMode","classic",List.of("classic","management")),
                Map.of("classic","经典模式","management","天文台经营模式"),"",null),
        new Control("观测数据",Field.choice("observationMode","catalog",List.of("catalog","image")),
                Map.of("catalog","星表","image","图像 · FITS"),"图像局仅交付 2048 × 2048 的单波段定标图像，整局固定。",null),
        new Control("观测站移动方式",Field.choice("movementMode","coordinates",List.of("fixed","surface","coordinates")),
                Map.of("fixed","禁止移动","surface","按地表距离移动","coordinates","移动至任意经纬度"),"",null),
        flag("revealLandingScope","告知开局限定范围",true,"向 Agent 公开恒星系范围、落点类型和是否仅限真实天体。指定的天体名称与编号保密。"),
        flag("revealStartCoordinates","告知起始经纬度",false,""),
        flag("allowWebSearch","允许联网搜索",true,"关闭后，Agent 仅使用本局观测、已有知识和本地计算。"),
        flag("timeForwardOnly","观测时间不可倒退",true,""),
        flag("allowDaylightObservation","允许白天进行观测",false,"关闭时，曝光全程的系内直射光和反射光总照度须低于 1 AU 太阳正照的 0.032%。"),
        new Control("加入随机测光误差",Field.flag("photometricNoise",true),Map.of(),
                "检出要求信噪比达到 5。60 秒曝光、误差设为 1% 时可达 6.00 等，2% 时为 5.20 等。关闭随机抽样后仍使用此灵敏度。",FLUX_SIGMA),
        new Control("加入随机定位误差",Field.flag("astrometricNoise",true),Map.of(),"在天球切平面上分别采样两个方向的误差。",POSITION_SIGMA),
        new Control("模拟大气视宁度",Field.flag("seeingEnabled",true),Map.of(),"按开局时各母恒星的辐照估算参考表温。对氢、氦、氮、氧和二氧化碳分别计算热逃逸，至少一种可保留时启用视宁度。1 ppm 表示向外通量的百万分之一。",SEEING_LENGTH,List.of(SEEING_MEDIAN,SEEING_SCATTER,EXOBASE_FACTOR,ESCAPE_PPM))
    );
    private static final RuleSchema<Object> SCHEMA = new RuleSchema<Object>(CONTROLS.stream().map(Control::field).toList());

    private static Control flag(String key,String label,boolean value,String hint) {
        return new Control(label,Field.flag(key,value),Map.of(),hint,null);
    }

    static Seeing.Thermal thermal(GameOptions opts){
        return new Seeing.Thermal(EXOBASE_FACTOR.resolve(opts==null?null:opts.seeingTemperatureFactor()),
                ESCAPE_PPM.resolve(opts==null?null:opts.seeingMaxEscapeFluxPpm()));
    }

    static ObservationWorld.StationRule startingAt(GameOptions opts,double lat,double lon) {
        var input=new HashMap<String,Object>();
        if (opts!=null) {
            if (opts.movementMode()!=null) input.put("movementMode",opts.movementMode().name());
            input.put("revealLandingScope",opts.revealLandingScope());
            input.put("revealStartCoordinates",opts.revealStartCoordinates());
            input.put("timeForwardOnly",opts.timeForwardOnly());
            input.put("allowDaylightObservation",opts.allowDaylightObservation());
            input.put("allowWebSearch",opts.allowWebSearch());
            input.put("photometricNoise",opts.photometricNoise());
            input.put("astrometricNoise",opts.astrometricNoise());
            input.put("seeingEnabled",opts.seeingEnabled());
            input.put("observationMode",Validation.valid(opts.observationMode(),"catalog","catalog","image"));
            input.put("gameMode",Validation.valid(opts.gameMode(),"classic","classic","management"));
        }
        var rules=SCHEMA.snapshot(input);
        boolean operating="management".equals(rules.values().get("gameMode"));
        ObservatoryBusiness.Config config=null;
        if(operating){
            config=opts.management()==null?ObservatoryBusiness.DEFAULT:opts.management();
            if(config.surveyFieldWidthDeg()!=null && config.surveyFieldWidthDeg()!=ObservatoryBusiness.SURVEY_FIELD_WIDTH_DEG)
                throw Validation.bad("便携镜视场边长固定为 "+ObservatoryBusiness.SURVEY_FIELD_WIDTH_DEG+" 度");
        }
        Seeing.Config seeing=rules.enabled("seeingEnabled")?
                (opts==null?new GameOptions(null,null,null,null,null,null):opts).seeingConfig():null;
        return new ObservationWorld.StationRule(ObservationWorld.Movement.valueOf((String)rules.values().get("movementMode")),lat,lon,
                rules.enabled("timeForwardOnly"),rules.enabled("revealStartCoordinates"),rules.enabled("allowDaylightObservation"),
                rules.enabled("photometricNoise"),FLUX_SIGMA.resolve(opts==null?null:opts.fluxNoisePercent()),rules.enabled("allowWebSearch"),
                rules.enabled("revealLandingScope"),Landings.LandingScope.from(opts),rules.enabled("astrometricNoise"),
                POSITION_SIGMA.resolve(opts==null?null:opts.astrometrySigmaArcsec()),config,seeing,
                SurfaceDaylight.THRESHOLD,operating?null:ObservationWorld.CLASSIC_FIELD_WIDTH_DEG,
                ObservationWorld.Mode.valueOf((String)rules.values().get("observationMode"))).forNewMatch();
    }
}
