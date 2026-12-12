package moe.pentyum.evernight.agent.astro;

record GenerationRules(String seed,int minPlanets,int maxPlanets,int maxMoons,double spacing,double eMax,double giantFraction,
             double albedoMin,double albedoMax,double tiltMax,double spinMinDays,double spinMaxDays){
    static GenerationRules defaults(){return new GenerationRules("nearby-sky-01",3,6,3,1.85,.09,.32,.08,.72,48,.32,2.8);}
    void validate(){
        if(seed==null||seed.isBlank()||seed.length()>120)throw Validation.bad("种子长度须为 1–120 个字符");
        Validation.count(minPlanets,3,1,8);Validation.count(maxPlanets,6,minPlanets,8);Validation.count(maxMoons,3,0,4);
        Validation.range(spacing,1.45,3,"轨道间距倍数");Validation.range(eMax,0,.18,"最大偏心率");
        Validation.range(giantFraction,0,1,"巨行星比例");
        Validation.range(albedoMin,0,1,"最低反射率");Validation.range(albedoMax,albedoMin,1,"最高反射率");
        Validation.range(tiltMax,0,175,"最大轴倾角");Validation.range(spinMinDays,.05,30,"最短自转周期");
        Validation.range(spinMaxDays,spinMinDays,300,"最长自转周期");
    }
}
