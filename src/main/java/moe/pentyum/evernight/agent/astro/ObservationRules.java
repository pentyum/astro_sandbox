package moe.pentyum.evernight.agent.astro;

import java.util.*;
import moe.pentyum.evernight.agent.interaction.RuleSchema;
import moe.pentyum.evernight.agent.interaction.RuleSchema.Field;

/** The form and the immutable settings of a new match use the same definitions. */
final class ObservationRules {
    record NumberParameter(String key,String label,double defaultValue,double min,double max) {
        double resolve(Double value){
            if(value==null)return defaultValue;
            GalaxyApi.range(value,min,max,label);
            return value;
        }
    }
    static final NumberParameter FLUX_SIGMA = new NumberParameter(
            "fluxNoisePercent","60 秒曝光时 2 等源的通量相对标准差 / %",1,0,100);
    record Control(String label, Field<?> field, Map<String,String> choiceLabels, String hint, NumberParameter parameter) {}
    static final List<Control> CONTROLS = List.of(
        new Control("观测站移动方式",Field.choice("movementMode","coordinates",List.of("fixed","surface","coordinates")),
                Map.of("fixed","禁止移动","surface","按地表距离移动","coordinates","移动至任意经纬度"),"",null),
        flag("revealLandingScope","告知开局限定范围",true,"向 Agent 公开恒星系范围、落点类型和是否仅限真实天体。指定的天体名称与编号保密。"),
        flag("revealStartCoordinates","告知起始经纬度",false,""),
        flag("allowWebSearch","允许联网搜索",true,"关闭后，Agent 仅使用本局观测、已有知识和本地计算。"),
        flag("timeForwardOnly","观测时间不可倒退",true,""),
        flag("allowDaylightObservation","允许白天进行观测",false,"关闭时，所有母恒星在地平线上方的亮面都须被完全遮住。"),
        new Control("加入随机测光误差",Field.flag("photometricNoise",true),Map.of(),
                "检出要求信噪比达到 5。60 秒曝光、误差设为 1% 时可达 6.00 等，2% 时为 5.20 等。关闭随机抽样后仍使用此灵敏度。",FLUX_SIGMA)
    );
    private static final RuleSchema<Object> SCHEMA = new RuleSchema<Object>(CONTROLS.stream().map(Control::field).toList());

    private static Control flag(String key,String label,boolean value,String hint) {
        return new Control(label,Field.flag(key,value),Map.of(),hint,null);
    }

    static WorldStore.StationRule startingAt(WorldFactory.Options opts,double lat,double lon) {
        var input=new HashMap<String,Object>();
        if (opts!=null) {
            if (opts.movementMode()!=null) input.put("movementMode",opts.movementMode().name());
            else if (Boolean.FALSE.equals(opts.allowStationMove())) input.put("movementMode","fixed");
            input.put("revealLandingScope",opts.revealLandingScope());
            input.put("revealStartCoordinates",opts.revealStartCoordinates());
            input.put("timeForwardOnly",opts.timeForwardOnly());
            input.put("allowDaylightObservation",opts.allowDaylightObservation());
            input.put("allowWebSearch",opts.allowWebSearch());
            input.put("photometricNoise",opts.photometricNoise());
        }
        var rules=SCHEMA.snapshot(input);
        return new WorldStore.StationRule(WorldStore.Movement.valueOf((String)rules.values().get("movementMode")),lat,lon,
                rules.enabled("timeForwardOnly"),rules.enabled("revealStartCoordinates"),rules.enabled("allowDaylightObservation"),
                rules.enabled("photometricNoise"),FLUX_SIGMA.resolve(opts==null?null:opts.fluxNoisePercent()),rules.enabled("allowWebSearch"),
                rules.enabled("revealLandingScope"),Population.LandingScope.from(opts));
    }
}
