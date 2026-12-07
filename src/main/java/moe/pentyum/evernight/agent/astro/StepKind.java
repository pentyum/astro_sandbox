package moe.pentyum.evernight.agent.astro;

import java.util.Locale;

enum StepKind {
    OBSERVATION, NOTE, CONCLUSION, FINAL, BUILD_SITE, EQUIP;

    String wireName(){return name().toLowerCase(Locale.ROOT);}
    boolean facility(){return this==BUILD_SITE || this==EQUIP;}

    static StepKind parse(String raw){
        if(raw==null||raw.length()>16)throw WorldFactory.bad("无效的步骤类型");
        String type=raw.strip();
        for(var kind:values())if(kind.wireName().equals(type))return kind;
        throw WorldFactory.bad("未知步骤类型");
    }
}
