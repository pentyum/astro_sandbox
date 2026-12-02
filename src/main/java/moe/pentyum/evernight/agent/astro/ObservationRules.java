package moe.pentyum.evernight.agent.astro;

import java.util.*;
import moe.pentyum.evernight.agent.interaction.RuleSchema;
import moe.pentyum.evernight.agent.interaction.RuleSchema.Field;

/** The form and the immutable settings of a new match use the same definitions. */
final class ObservationRules {
    record Control(String label, Field<?> field, Map<String,String> choiceLabels, String hint) {}
    static final List<Control> CONTROLS = List.of(
        new Control("观测站移动方式",Field.choice("movementMode","coordinates",List.of("fixed","surface","coordinates")),
                Map.of("fixed","禁止移动","surface","按地表距离移动","coordinates","移动至任意经纬度"),""),
        flag("revealStartCoordinates","告知起始经纬度",true,""),
        flag("timeForwardOnly","观测时间不可倒退",false,""),
        flag("allowDaylightObservation","允许白天进行观测",false,"关闭时，所有母恒星在地平线上方的亮面都须被完全遮住。")
    );
    private static final RuleSchema<Object> SCHEMA = new RuleSchema<Object>(CONTROLS.stream().map(Control::field).toList());

    private static Control flag(String key,String label,boolean value,String hint) {
        return new Control(label,Field.flag(key,value),Map.of(),hint);
    }

    static WorldStore.StationRule startingAt(WorldFactory.Options opts,double lat,double lon) {
        var input=new HashMap<String,Object>();
        if (opts!=null) {
            if (opts.movementMode()!=null) input.put("movementMode",opts.movementMode().name());
            else if (Boolean.FALSE.equals(opts.allowStationMove())) input.put("movementMode","fixed");
            input.put("revealStartCoordinates",opts.revealStartCoordinates());
            input.put("timeForwardOnly",opts.timeForwardOnly());
            input.put("allowDaylightObservation",opts.allowDaylightObservation());
        }
        var rules=SCHEMA.snapshot(input);
        return new WorldStore.StationRule(WorldStore.Movement.valueOf((String)rules.values().get("movementMode")),lat,lon,
                rules.enabled("timeForwardOnly"),rules.enabled("revealStartCoordinates"),rules.enabled("allowDaylightObservation"));
    }
}
