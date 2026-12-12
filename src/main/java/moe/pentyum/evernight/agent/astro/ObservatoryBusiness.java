package moe.pentyum.evernight.agent.astro;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import static moe.pentyum.evernight.agent.astro.Validation.bad;

/** A run owns its survey instrument, clock, account and independently bookable telescopes. */
final class ObservatoryBusiness {
    static final double DEFAULT_SURVEY_APERTURE_MM=40;
    static final double SURVEY_FIELD_WIDTH_DEG=60;
    static final double SURVEY_MAX_SECONDS=60;
    static final double REFERENCE_APERTURE_MM=100;
    static double collectingAreaRatio(double apertureMm){return Math.pow(apertureMm/REFERENCE_APERTURE_MM,2);}
    record Telescope(String id,String name,double apertureMm,
                     @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Double fieldWidthDeg,
                     BigDecimal price,BigDecimal perSecond,
                     @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Double fieldRadiusDeg){
        Telescope {
            if(id==null||!id.matches("[a-z][a-z0-9_-]{0,31}"))throw bad("设备代号须由小写字母开头，最多 32 个字符");
            name=Validation.required(name,"设备名称",40);
            Validation.range(apertureMm,20,2000,"口径（毫米）");
            if((fieldWidthDeg==null)==(fieldRadiusDeg==null))throw bad("设备须指定唯一的方形视场边长或历史视场半径");
            if(fieldWidthDeg!=null)Validation.range(fieldWidthDeg,.01,179,"视场边长");
            else Validation.range(fieldRadiusDeg,.01,180,"视场半径");
            money(price,"设备价格");money(perSecond,"设备每秒曝光费");
        }
        double lightFactor(){return collectingAreaRatio(apertureMm);}
        Telescope forNewMatch(){
            if(fieldWidthDeg!=null)return this;
            // When cloning an old game, use today's preset or a custom instrument's full diameter.
            double width=DEFAULT.telescopes.stream().filter(t->t.id.equals(id)).mapToDouble(Telescope::fieldWidthDeg)
                    .findFirst().orElse(2*fieldRadiusDeg);
            return new Telescope(id,name,apertureMm,width,price,perSecond,null);
        }
        void validateRadius(Double radius){
            if(radius==null)return;
            if(fieldWidthDeg==null)Validation.range(radius,.001,fieldRadiusDeg,"天区半径");
            else if(radius!=fieldWidthDeg/2)throw bad("本设备为固定方形视场，请省略 radius");
        }
    }
    enum FundingMode { finite, unlimited }
    record Config(FundingMode fundingMode,@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) BigDecimal budget,
                  BigDecimal buildCost,BigDecimal surveyPerSecond,double surveyMaxSeconds,
                  double surveyNoiseFactor,Double surveyApertureMm,List<Telescope> telescopes,Boolean pvp,Integer phaseTimeoutSeconds,Double matchDurationSeconds,
                  @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Double surveyFieldWidthDeg){
        boolean competitive(){return Boolean.TRUE.equals(pvp);}
        Config {
            if(pvp==null)pvp=false;
            if(phaseTimeoutSeconds==null)phaseTimeoutSeconds=300;
            if(phaseTimeoutSeconds<10 || phaseTimeoutSeconds>86400)throw bad("阶段等待须在 10 至 86400 现实秒之间");
            if(matchDurationSeconds==null)matchDurationSeconds=365.25*86400;
            Validation.range(matchDurationSeconds,.001,1e12,"比赛截止时刻");
            if(fundingMode==null)fundingMode=FundingMode.finite;
            if(fundingMode==FundingMode.unlimited)budget=null;
            else if(budget==null||budget.signum()<0||budget.compareTo(amount("1000000000"))>0||budget.stripTrailingZeros().scale()>2)
                throw bad("初始经费须为 0 至十亿之间的数，最多两位小数");
            money(buildCost,"建站费");money(surveyPerSecond,"勘测每秒费用");
            // Snapshots without a square field used a circular survey.
            if(surveyFieldWidthDeg!=null)Validation.range(surveyFieldWidthDeg,.01,179,"便携镜视场边长");
            Validation.range(surveyMaxSeconds,.001,SURVEY_MAX_SECONDS,"勘测最长曝光");
            if(BigDecimal.valueOf(surveyMaxSeconds).stripTrailingZeros().scale()>3)throw bad("曝光上限最多三位小数");
            Validation.range(surveyNoiseFactor,1,100,"勘测误差倍率");
            if(surveyApertureMm==null)surveyApertureMm=DEFAULT_SURVEY_APERTURE_MM;
            Validation.range(surveyApertureMm,20,2000,"便携望远镜口径（毫米）");
            if(telescopes==null||telescopes.isEmpty()||telescopes.size()>16||telescopes.stream().anyMatch(Objects::isNull))
                throw bad("请配置 1 至 16 款望远镜");
            telescopes=List.copyOf(telescopes);
            if(telescopes.stream().map(Telescope::id).distinct().count()!=telescopes.size())throw bad("设备代号不能重复");
        }
        Config forNewMatch(){
            if(surveyFieldWidthDeg!=null && surveyFieldWidthDeg==SURVEY_FIELD_WIDTH_DEG &&
                    telescopes.stream().allMatch(t->t.fieldWidthDeg()!=null))return this;
            var equipment=telescopes.stream().map(Telescope::forNewMatch).toList();
            return new Config(fundingMode,budget,buildCost,surveyPerSecond,surveyMaxSeconds,
                    surveyNoiseFactor,surveyApertureMm,equipment,pvp,phaseTimeoutSeconds,matchDurationSeconds,SURVEY_FIELD_WIDTH_DEG);
        }
        BigDecimal remaining(BigDecimal spent){return fundingMode==FundingMode.finite?budget.subtract(spent):null;}
        Telescope instrument(String id){
            return telescopes.stream().filter(t->t.id.equals(id)).findFirst().orElseThrow(()->bad("请指定设备目录中的 telescope"));
        }
    }
    static final Config DEFAULT=new Config(FundingMode.finite,amount("10000"),amount("500"),amount("0.20"),SURVEY_MAX_SECONDS,5,DEFAULT_SURVEY_APERTURE_MM,List.of(
            new Telescope("wide","广域巡天镜",80,3d,amount("700"),amount("0.50"),null),
            new Telescope("standard","通用望远镜",150,1.5,amount("1500"),amount("1"),null),
            new Telescope("deep","深场望远镜",400,1d,amount("3500"),amount("2.50"),null)),false,300,365.25*86400,SURVEY_FIELD_WIDTH_DEG);
    private static BigDecimal amount(String value){return new BigDecimal(value);}
    private static void money(BigDecimal v,String label){
        if(v==null||v.signum()<=0||v.compareTo(amount("1000000000"))>0||v.stripTrailingZeros().scale()>2)
            throw bad(label+"须为正数，最多两位小数且不超过十亿");
    }
    record Site(int id,ObservationWorld.Coordinates location,boolean hidden,String telescope,double availableAt){}
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties("balance")
    record State(double clock,ObservationWorld.Coordinates surveyLocation,boolean surveyHidden,
                 double surveyAvailableAt,int surveyStep,List<Site> sites){
        static State initial(ObservationWorld.StationRule rule){
            return new State(0,new ObservationWorld.Coordinates(rule.lat(),rule.lon()),
                    !rule.revealStartCoordinates(),0,0,List.of());
        }
        Site site(Integer id){
            if(id==null||id<1||id>sites.size())throw bad("当前运行没有该台址");
            return sites.get(id-1);
        }
        Summary view(Config config,BigDecimal spent){
            var publicSites=sites.stream().map(s->new PublicSite(s.id,s.telescope,s.availableAt,
                    s.hidden?null:s.location.lat(),s.hidden?null:s.location.lon())).toList();
            return new Summary(config.fundingMode,config.remaining(spent),spent,clock,surveyStep,surveyAvailableAt,
                    surveyHidden?null:surveyLocation.lat(),surveyHidden?null:surveyLocation.lon(),publicSites);
        }
    }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record PublicSite(int siteId,String telescope,double availableAt,Double lat,Double lon){}
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record Summary(FundingMode fundingMode,BigDecimal balance,BigDecimal spent,double clock,int surveyStep,double surveyAvailableAt,
                   Double surveyLat,Double surveyLon,List<PublicSite> sites){}
    record SurveyPoint(ObservationWorld.Coordinates location,boolean hidden,double availableAt){}
    static double shutterEnd(double start,BigDecimal exposure){
        return BigDecimal.valueOf(start).add(exposure).doubleValue();
    }
    record Charge(String activity,Integer siteId,String telescope,BigDecimal cost,
                  @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) BigDecimal balance,
                  @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) BigDecimal spent,
                  @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Integer surveyStep){}
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties("maxRadius") // Old PvP bookings stored the redundant circular limit.
    record Plan(State next,Charge charge,ObservationWorld.Coordinates location,boolean hidden,double time,
                BigDecimal exposure,double lightFactor,double noiseFactor){}
    interface Order {
        Double t(); Double lat(); Double lon(); ObservationWorld.SurfaceMove move(); Integer siteId();
        Integer surveyStep(); String telescope(); BigDecimal exposureSeconds();
    }
    static Plan plan(ObservationWorld.StationRule rule,State state,BigDecimal previouslySpent,StepKind kind,Order a,int step,Ellipsoid shape,SurveyPoint selected){
        Config cfg=rule.management();
        boolean build=kind==StepKind.BUILD_SITE,equip=kind==StepKind.EQUIP;
        boolean scout=!build&&!equip&&a.siteId()==null;
        if(build&&a.siteId()!=null || !build&&!equip&&a.telescope()!=null)throw bad("建站时自动分配 siteId，只有建站或换机可指定 telescope");
        if(!scout&&(a.lat()!=null||a.lon()!=null||a.move()!=null))throw bad("已设台址固定；请先移动便携仪器勘测");
        Site site=scout||build?null:state.site(a.siteId());
        ObservationWorld.Coordinates loc=site==null?state.surveyLocation:site.location;
        boolean hidden=site==null?state.surveyHidden:site.hidden;
        if(scout){
            loc=rule.nextSite(loc,hidden,a.lat(),a.lon(),a.move(),shape);
            if(a.lat()!=null&&a.lon()!=null)hidden=false;
        }
        double ready=site==null?state.surveyAvailableAt:site.availableAt;
        if(selected!=null){
            loc=selected.location;
            hidden=selected.hidden;
            ready=selected.availableAt;
        }
        double t=a.t()==null?Math.max(state.clock,ready):a.t();
        Validation.finite(t,"调度时刻");
        if(t<state.clock||t<ready)throw bad("调度时刻过早，最早可用时刻为 "+Math.max(state.clock,ready)+" 秒");
        if(build){
            if(state.surveyStep==0)throw bad("请先完成一次便携勘测，再在该位置设站");
            var location=loc;
            if(state.sites.stream().anyMatch(s->Math.abs(location.lat()-s.location.lat())<1e-9 &&
                    (Math.abs(location.lat())==90||Math.abs(Math.IEEEremainder(location.lon()-s.location.lon(),360))<1e-9)))
                throw bad("该位置已有台址，请换机或前往新位置勘测");
        }
        Telescope instrument=scout?null:cfg.instrument(build||equip?a.telescope():site.telescope);
        if(equip && instrument.id.equals(site.telescope))throw bad("台址已安装该设备");
        BigDecimal exposure=null, cost;
        double end=t;
        if(build||equip)cost=build?cfg.buildCost.add(instrument.price):instrument.price;
        else{
            BigDecimal limit=scout?BigDecimal.valueOf(cfg.surveyMaxSeconds):BigDecimal.valueOf(3600);
            exposure=Exposure.duration(a.exposureSeconds()==null?Exposure.DEFAULT.min(limit):a.exposureSeconds());
            if(exposure.compareTo(limit)>0)throw bad("便携勘测曝光上限为 "+limit+" 秒");
            end=shutterEnd(t,exposure);
            if(!Double.isFinite(end)||end<=t)throw bad("该时刻无法表示曝光区间");
            cost=(scout?cfg.surveyPerSecond:instrument.perSecond).multiply(exposure).setScale(2,RoundingMode.CEILING);
        }
        var spent=previouslySpent.add(cost);
        var balance=cfg.remaining(spent);
        if(balance!=null && balance.signum()<0)throw bad("经费不足，本次需要 "+cost+"，余额 "+cfg.remaining(previouslySpent));
        int id=build?state.sites.size()+1:site==null?0:site.id;
        List<Site> sites=state.sites;
        if(!scout){
            sites=new ArrayList<>(sites);
            var updated=new Site(id,loc,hidden,instrument.id,end);
            if(build)sites.add(updated);else sites.set(id-1,updated);
        }
        var next=new State(t,scout?loc:state.surveyLocation,scout?hidden:state.surveyHidden,
                scout?end:state.surveyAvailableAt,scout?step:state.surveyStep,sites);
        String activity=kind.wireName();
        if(!build&&!equip)activity=scout?"survey":"exposure";
        Integer sourceSurvey=null;
        if(build)sourceSurvey=a.surveyStep()==null?state.surveyStep:a.surveyStep();
        var charge=new Charge(activity,scout?null:id,scout?null:instrument.id,cost,balance,spent,sourceSurvey);
        return new Plan(next,charge,loc,hidden,t,exposure,
                scout?collectingAreaRatio(cfg.surveyApertureMm):instrument.lightFactor(),scout?cfg.surveyNoiseFactor:1);
    }
}
