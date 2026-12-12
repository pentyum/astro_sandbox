package moe.pentyum.evernight.agent.astro;

import java.math.BigDecimal;
import java.util.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;

/** God-view film data at accepted shutter/operation times. Surface axes are 0°E, 90°E, north. */
record SiteFilm(double initialLon,List<Station> sites,List<Moment> moments,Ellipsoid shape,boolean classic,List<PlayerTrack> players,Map<Integer,ReplayJourney> journeys) {
    record Position(int step,double lat,double lon){}
    record PlayerTrack(Integer playerNumber,List<Position> positions){}
    record Station(int id,double lat,double lon,int builtAt,List<Installation> history,String label){}
    record Installation(int step,String telescope,double availableAt){}
    record Moment(int step,double t,String activity,Integer siteId,String instrument,BigDecimal cost,
                  BigDecimal spent,BigDecimal balance,Double seeing,Double lat,Double lon,
                  @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String pointLabel,Lighting illumination){}
    record Lighting(List<Vec> lights,Double brightnessEpoch){}
    static Lighting illumination(ObservationWorld.Game game,Stars.Star host,double t){
        var world=game.world();
        if(game.rule().daylightThreshold()!=null)
            return new Lighting(List.of(),t);
        var states=SystemModel.states(world,host,t);
        var body=world.station();
        var centre=states.get(body.key());
        var axes=site(body,centre,t,0,0,host);
        return new Lighting(world.bodies().stream().filter(Body::star).map(star->{
            Vec ray=states.get(star.key()).p().sub(centre.p()).unit();
            return new Vec(ray.dot(axes.up()),ray.dot(axes.east()),ray.dot(axes.north()));
        }).toList(),null);
    }
    static SiteFilm build(ObservationWorld.Game game,Stars.Star host,List<RunProtocol.Event> events){
        var cfg=game.rule().management();
        var lights=new HashMap<Double,Lighting>();
        java.util.function.Function<Double,Lighting> at=t->lights.computeIfAbsent(t,k->illumination(game,host,k));
        var sites=new LinkedHashMap<Integer,Station>();
        var moments=new ArrayList<Moment>();
        var positions=new ArrayList<Position>();
        positions.add(new Position(0,game.rule().lat(),game.rule().lon()));
        var journeys=new LinkedHashMap<Integer,ReplayJourney>();
        var lastPosition=new ObservationWorld.Coordinates(game.rule().lat(),game.rule().lon());
        BigDecimal spent=BigDecimal.ZERO;
        moments.add(new Moment(0,0,"opening",null,null,null,spent,cfg==null?null:cfg.remaining(spent),null,game.rule().lat(),game.rule().lon(),null,at.apply(0d)));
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
                        sites.put(c.siteId(),new Station(c.siteId(),e.lat(),e.lon(),e.step(),new ArrayList<>(),null));
                        seeing=c.surveyStep()==null?latestSurvey:surveys.get(c.surveyStep());
                    }
                    if(seeing!=null)siteSeeing.put(c.siteId(),seeing);
                    else seeing=siteSeeing.get(c.siteId());
                    double free=e.exposureSeconds()==null?e.t():ObservatoryBusiness.shutterEnd(e.t(),e.exposureSeconds());
                    sites.get(c.siteId()).history().add(new Installation(e.step(),instrument,free));
                }
            }
            if("observation".equals(e.type()) && (cfg==null || "survey".equals(activity))){
                var end=new ObservationWorld.Coordinates(e.lat(),e.lon());
                var journey=ReplayJourney.between(lastPosition,end,e.move(),game.world().station().surface());
                if(journey!=null){
                    journeys.put(e.step(),journey);
                    if(cfg!=null)positions.add(new Position(e.step(),e.lat(),e.lon()));
                }
                lastPosition=end;
            }
            moments.add(new Moment(e.step(),e.t(),activity,c==null?null:c.siteId(),instrument,c==null?null:c.cost(),
                    spent,c==null?moments.getLast().balance():c.balance(),seeing,cfg==null||c!=null?e.lat():null,cfg==null||c!=null?e.lon():null,null,at.apply(e.t())));
        }
        var players=cfg==null?List.<PlayerTrack>of():List.of(new PlayerTrack(null,List.copyOf(positions)));
        return new SiteFilm(game.rule().lon(),List.copyOf(sites.values()),moments,game.world().station().shape(),cfg==null,players,journeys);
    }
}
