package moe.pentyum.evernight.agent.astro;

import java.math.BigDecimal;
import java.util.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;

/** God-view film data at accepted shutter/operation times. Surface axes are 0°E, 90°E, north. */
record SiteFilm(double initialLon,List<Station> sites,List<Moment> moments,Ellipsoid shape) {
    record Station(int id,double lat,double lon,int builtAt,List<Installation> history){}
    record Installation(int step,String telescope,double availableAt){}
    record Moment(int step,double t,String activity,Integer siteId,String instrument,BigDecimal cost,
                  BigDecimal spent,BigDecimal balance,Double seeing,Double lat,Double lon,List<Vec> lights){}
    static List<Vec> illumination(World world,Stars.Star host,double t){
        var states=SystemModel.states(world,host,t);
        var body=world.station();
        var centre=states.get(body.key());
        var axes=site(body,centre,t,0,0,host);
        return world.bodies().stream().filter(Body::star).map(star->{
            Vec ray=states.get(star.key()).p().sub(centre.p()).unit();
            return new Vec(ray.dot(axes.up()),ray.dot(axes.east()),ray.dot(axes.north()));
        }).toList();
    }
    static SiteFilm build(WorldStore.Game game,Stars.Star host,List<RunJournal.Event> events){
        var cfg=game.rule().management();
        var lights=new HashMap<Double,List<Vec>>();
        java.util.function.Function<Double,List<Vec>> at=t->lights.computeIfAbsent(t,k->illumination(game.world(),host,k));
        var sites=new LinkedHashMap<Integer,Station>();
        var moments=new ArrayList<Moment>();
        BigDecimal spent=BigDecimal.ZERO;
        moments.add(new Moment(0,0,"opening",null,null,null,spent,cfg.remaining(spent),null,null,null,at.apply(0d)));
        var surveys=new HashMap<Integer,Double>();
        var siteSeeing=new HashMap<Integer,Double>();
        Double latestSurvey=null;
        for(var e:events){
            var c=e.charge();
            var seeing=e.seeingArcsec();
            String instrument=null,activity=e.type();
            if(c!=null){
                activity=c.activity();
                spent=spent.add(c.cost());
                if(activity.equals("survey")){
                    latestSurvey=seeing;surveys.put(e.step(),seeing);
                }else if(activity.equals("rented_exposure")){
                    instrument=cfg.instrument(c.telescope()).name();
                }else{
                    instrument=cfg.instrument(c.telescope()).name();
                    if(activity.equals("build_site")){
                        sites.put(c.siteId(),new Station(c.siteId(),e.lat(),e.lon(),e.step(),new ArrayList<>()));
                        seeing=c.surveyStep()==null?latestSurvey:surveys.get(c.surveyStep());
                    }
                    if(seeing!=null)siteSeeing.put(c.siteId(),seeing);
                    else seeing=siteSeeing.get(c.siteId());
                    double free=e.exposureSeconds()==null?e.t():ObservatoryBusiness.shutterEnd(e.t(),e.exposureSeconds());
                    sites.get(c.siteId()).history().add(new Installation(e.step(),instrument,free));
                }
            }
            moments.add(new Moment(e.step(),e.t(),activity,c==null?null:c.siteId(),instrument,c==null?null:c.cost(),
                    spent,c==null?moments.getLast().balance():c.balance(),seeing,c==null?null:e.lat(),c==null?null:e.lon(),at.apply(e.t())));
        }
        return new SiteFilm(game.rule().lon(),List.copyOf(sites.values()),moments,game.world().station().shape());
    }
}
