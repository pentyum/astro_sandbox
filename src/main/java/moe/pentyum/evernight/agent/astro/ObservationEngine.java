package moe.pentyum.evernight.agent.astro;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.*;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.RunJournal.*;
import moe.pentyum.evernight.agent.astro.CatalogDetector.Band;

/** Computes an exposure from an immutable journal snapshot without accessing the database. */
@org.springframework.stereotype.Component
final class ObservationEngine {
    private final Sky sky;
    private final TargetIndex names;
    private final SecureRandom random=new SecureRandom();

    ObservationEngine(Sky sky,TargetIndex names){this.sky=sky;this.names=names;}

    record Result(Capture capture,List<Truth> truth){}
    record Pointing(double az,double alt,double radius,double mag){}
    Result observe(WorldStore.Game game,WorldStore.Coordinates station,double t,Pointing pointing,
                   boolean hidden,Band band,BigDecimal requestedExposure,ObservatoryBusiness.Plan plan,int step,int round){
        var rule=game.rule();
        boolean portable=plan!=null && "survey".equals(plan.charge().activity());
        double az=pointing.az(),alt=pointing.alt(),radius=pointing.radius(),mag=pointing.mag();
        BigDecimal exposure=plan==null?Exposure.duration(requestedExposure):plan.exposure();
        double seconds=exposure.doubleValue();
        double area=plan==null?1:plan.lightFactor();
        double effective=seconds*area;
        Double seeing=Seeing.at(game,station);
        double width=Seeing.widthFactor(seeing,area);
        double factor=plan==null?1:plan.noiseFactor();
        double percent=rule.fluxNoisePercent()*factor;
        double positionSigma=rule.astrometricNoise()?rule.astrometrySigmaArcsec()*factor*width*sqrt(60/effective):0;
        var detector=new CatalogDetector(rule.photometricNoise(),percent,effective,width);
        double depth=detector.limitingMagnitude();
        double limit=min(mag,depth);
        var field=Exposure.integrate(sky,game,t,station,seconds,az,alt,radius,band,limit);
        var ordered=new ArrayList<>(field.rows());
        Collections.shuffle(ordered,random);
        var numbers=new HashMap<String,CatalogNumber>();
        var publicRows=new ArrayList<Numbered>();
        var truth=new LinkedHashMap<String,Sky.Row>();
        for(var row:field.midSky())truth.put(row.id(),row);
        for(var row:ordered){
            Double measured=detector.measure(band.magnitude(row),limit,random);
            if(measured==null)continue;
            var number=new CatalogNumber(round,publicRows.size()+1);
            publicRows.add(Numbered.measured(number,row,band,measured,positionSigma,portable,random));
            numbers.put(row.id(),number);
            truth.put(row.id(),row);
        }
        var all=new ArrayList<Truth>();
        for(var row:truth.values()){
            String ref=field.refs().get(row.id());
            all.add(Truth.from(row,names.get(game.world(),ref).name(),ref,numbers.get(row.id())));
        }
        var capture=new Capture("horizontal",step,t,hidden?null:station.lat(),hidden?null:station.lon(),az,alt,radius,mag,rule.allowStationMove(),publicRows.size(),publicRows,rule.movementMode(),band,exposure,depth,round,positionSigma,seeing);
        return new Result(capture,all);
    }
}
