package moe.pentyum.evernight.agent.astro;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.*;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Measurement.*;
import moe.pentyum.evernight.agent.astro.CatalogDetector.Band;

/** Computes from an immutable journal snapshot. The catalogue is read before the integration loop. */
@org.springframework.stereotype.Component
final class ObservationEngine {
    private final Sky sky;
    private final TargetIndex names;
    private final SecureRandom random=new SecureRandom();

    ObservationEngine(Sky sky,TargetIndex names){this.sky=sky;this.names=names;}

    record Result(Capture capture,List<Truth> truth,byte[] fits){}
    Result observe(ObservationWorld.Game game,ObservationWorld.Coordinates station,double t,Exposure.Pointing pointing,
                   boolean hidden,Band band,BigDecimal requestedExposure,ObservatoryBusiness.Plan plan,int step,int round){
        var rule=game.rule();
        boolean portable=plan!=null && "survey".equals(plan.charge().activity());
        double az=pointing.az(),alt=pointing.alt(),radius=pointing.radius();
        Double mag=pointing.mag();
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
        double limit=mag==null?depth:min(mag,depth);
        var image=rule.imaging()?new ImageDetector(ImageDetector.Camera.of(pointing,band,t,seconds,area,seeing,
                rule.photometricNoise(),percent,factor),positionSigma,new SplittableRandom(random.nextLong())):null;
        var field=Exposure.integrate(sky,game,t,station,seconds,pointing,band,limit,image);
        var product=image==null?null:image.finish();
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
            all.add(Truth.from(row,names.observationName(game.world(),ref),ref,numbers.get(row.id())));
        }
        var capture=new Capture("horizontal",step,t,hidden?null:station.lat(),hidden?null:station.lon(),az,alt,radius,mag,
                image==null?publicRows.size():null,image==null?publicRows:null,rule.movementMode(),band,exposure,
                CatalogDetector.reportedDepth(depth,pointing.fieldWidthDeg()==null),round,positionSigma,seeing,pointing.fieldWidthDeg(),
                product==null?null:product.info());
        return new Result(capture,all,product==null?null:product.fits());
    }
}
