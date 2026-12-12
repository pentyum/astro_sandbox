package moe.pentyum.evernight.agent.astro;

import java.math.BigDecimal;
import java.util.*;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

/** One tracked pointing. Sum linear flux over the entire open shutter, including intervals of zero light. */
final class Exposure {
    static final BigDecimal DEFAULT=BigDecimal.valueOf((long)CatalogDetector.REFERENCE_SECONDS);
    static BigDecimal duration(BigDecimal supplied){
        if(supplied==null)return DEFAULT;
        if(supplied.signum()<=0||supplied.compareTo(BigDecimal.valueOf(3600))>0||supplied.stripTrailingZeros().scale()>3)
            throw Validation.bad("曝光时间应为 0.001 至 3600 秒，精确到毫秒");
        return supplied.stripTrailingZeros();
    }

    record Pointing(double az,double alt,double radius,Double mag,Double fieldWidthDeg){}
    record Field(List<Sky.Row> rows,List<Sky.Row> midSky,Map<String,String> refs){}

    static Field integrate(Sky sky,ObservationWorld.Game game,double t,ObservationWorld.Coordinates station,
                           double seconds,Pointing pointing,CatalogDetector.Band band,double limit){
        return integrate(sky,game,t,station,seconds,pointing,band,limit,null);
    }
    static Field integrate(Sky sky,ObservationWorld.Game game,double t,ObservationWorld.Coordinates station,
                           double seconds,Pointing pointing,CatalogDetector.Band band,double limit,ImageDetector image){
        if(!Double.isFinite(t+seconds)||t+seconds<=t)throw Validation.bad("该时刻无法表示曝光区间");
        var w=game.world();
        double lat=station.lat(),lon=station.lon();
        boolean daylight=game.rule().allowDaylightObservation();
        var start=sky.observingSite(w,t,lat,lon,daylight,game.rule().daylightThreshold());
        var square=pointing.fieldWidthDeg()==null?null:Sky.square(start.site(),pointing.az(),pointing.alt(),pointing.fieldWidthDeg());
        Stars.Filter field=square==null?Sky.cone(start.site(),pointing.az(),pointing.alt(),pointing.radius()):square;
        if(image!=null){
            image.open(square);
            double edge=tan(image.searchWidth()*RAD/2);
            field=ray->square.contains(ray,edge);
        }
        var refs=new HashMap<String,String>();
        var sums=new LinkedHashMap<String,Integral>();
        var unknownLocalV=new HashSet<String>();
        // Nested composite Simpson grids share the site/ephemerides. The middle is always a node.
        int coarsePairs=max(1,(int)ceil(seconds/30));
        int finePerCoarse=max(1,(int)ceil(seconds/(2*coarsePairs*2.0)));
        int coarseSteps=2*coarsePairs,steps=coarseSteps*finePerCoarse;
        // Without random scatter, the mean cannot exceed the brightest unobscured sample.
        // Form the union before summing so that dimmer samples of an admitted star still contribute.
        boolean scatter=game.rule().photometricNoise() && game.rule().fluxNoisePercent()>0;
        var sources=sky.stars.all;
        if(square!=null){
            // A faint source contributes to pixels even if it cannot be detected on its own.
            sources=sky.gaia.candidates(start.eye(),square.aim(),image==null?pointing.fieldWidthDeg():image.searchWidth(),t,seconds,
                    band,image==null?limit:image.sourceDepth(),scatter||image!=null);
        }
        var tracked=image==null?null:Stars.tracked(sources,start.eye(),square.aim(),image.searchWidth(),t,seconds);
        Iterable<Stars.Star> candidates=sources;
        if(!scatter&&image==null){
            var possible=new LinkedHashSet<Stars.Star>();
            var excluded=Set.copyOf(w.backgroundExclusions());
            for(int j=0;j<=coarseSteps;j++){
                var c=j==0?start:sky.observingSite(w,t+seconds*j/coarseSteps,lat,lon,daylight,game.rule().daylightThreshold());
                var lights=sky.stars.observe(sources,c.eye(),c.time(),band==CatalogDetector.Band.G?limit:Double.POSITIVE_INFINITY,
                        field,excluded,Occultation.Horizon.at(c.site().up(),c.eye().v()));
                for(var light:lights){
                    Double m=switch(band){case G->Double.valueOf(light.g());case BP->light.bp();case RP->light.rp();case V->light.johnsonV();};
                    if(m!=null && m<=limit+1e-12)possible.add(light.source());
                }
            }
            candidates=possible;
        }
        // The limb of a nearby body may fall inside the frame even if its centre is outside.
        Stars.Filter localField=image==null?field:ray->square.aim().dot(ray)>0;
        List<Sky.Row> midSky=null;
        for(int i=0;i<=steps;i++){
            double epoch=t+seconds*i/steps;
            var c=i==0?start:sky.observingSite(w,epoch,lat,lon,daylight,game.rule().daylightThreshold());
            if(i==steps/2)midSky=sky.catalogue(c,epoch,lat,lon,0,0,180,Stars.LIMIT,refs).sources();
            double fromMiddle=abs(i-steps*.5);
            double localWeight=weight(i,steps);
            sky.localSamples(c,localField,Double.POSITIVE_INFINITY,image==null?refs:null,
                    (row,reflection)->{
                        if(image!=null)image.sample(c.site(),row,localWeight,reflection);
                        else if(band==CatalogDetector.Band.V && row.mag_v()==null)unknownLocalV.add(row.id());
                        else add(sums,row,band,localWeight,fromMiddle);
                    });
            if(i%finePerCoarse==0){
                double starWeight=weight(i/finePerCoarse,coarseSteps);
                sky.background(c,tracked==null?candidates:tracked.at(c.eye()),field,Double.POSITIVE_INFINITY,image==null?refs:null,
                        row->{
                            if(image!=null)image.sample(c.site(),row,starWeight);
                            else add(sums,row,band,starWeight,fromMiddle);
                        });
            }
        }
        sums.keySet().removeAll(unknownLocalV);
        return new Field(sums.values().stream().map(Integral::row).toList(),midSky,refs);
    }
    private static double weight(int i,int steps){
        return (i==0||i==steps?1:i%2==0?2:4)/(3.0*steps);
    }
    private static void add(Map<String,Integral> sums,Sky.Row row,CatalogDetector.Band band,double weight,double fromMiddle){
        Double measured=band.magnitude(row);
        if(measured==null||!Double.isFinite(measured))return;
        sums.computeIfAbsent(row.id(),ignored->new Integral()).add(row,measured,weight,fromMiddle);
    }
    private static final class Integral {
        double g,bp,rp,v,x,y,z,nearest=Double.POSITIVE_INFINITY;
        Sky.Row representative;
        boolean missingV;
        void add(Sky.Row row,double magnitude,double weight,double fromMiddle){
            g+=Bands.flux(row.mag_g())*weight;
            if(row.mag_bp()!=null)bp+=Bands.flux(row.mag_bp())*weight;
            if(row.mag_rp()!=null)rp+=Bands.flux(row.mag_rp())*weight;
            if(row.mag_v()!=null)v+=Bands.flux(row.mag_v())*weight;else missingV=true;
            double light=Bands.flux(magnitude)*weight;
            Vec h=polar(row.az_deg()*RAD,row.alt_deg()*RAD);
            x+=light*h.x();y+=light*h.y();z+=light*h.z();
            if(fromMiddle<nearest){nearest=fromMiddle;representative=row;}
        }
        Sky.Row row(){
            var r=representative;
            Vec h=new Vec(x,y,z);
            return new Sky.Row(r.id(),h.lon(),h.lat(),Bands.mag(g),bp>0?Bands.mag(bp):null,rp>0?Bands.mag(rp):null,!missingV&&v>0?Bands.mag(v):null,
                    r.angular_diameter_arcsec(),r.illuminated_fraction(),r.spectral_type(),r.radial_velocity_kms());
        }
    }
}
