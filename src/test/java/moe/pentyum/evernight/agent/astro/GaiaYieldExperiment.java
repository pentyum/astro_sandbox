package moe.pentyum.evernight.agent.astro;

import java.util.*;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import static moe.pentyum.evernight.agent.astro.Vec.*;

/** Read-only, fixed ICRS pointings. No Spring application, DDL, game state, or full-table exports. */
final class GaiaYieldExperiment {
    private static final double[][] CENTERS={{0,1.194},{45,0},{90,30},{135,-30},{180,55},{225,-15},{270,-15},{315,45}};
    private static final int REPEATS=32;
    private static final SystemModel.Site AXES=new SystemModel.Site(null,gal(Y),gal(X),gal(Z));

    public static void main(String[] args)throws Exception{
        var env=new StandardEnvironment();
        String url=env.getRequiredProperty("ASTRO_DB_URL");
        try(var ds=new SingleConnectionDataSource(url,env.getProperty("ASTRO_DB_USER","astro"),DatabasePassword.read(env),true)){
            ds.getConnection().setReadOnly(true);
            if(!ds.getConnection().isReadOnly())throw new IllegalStateException("Read-only connection required");
            var db=new JdbcTemplate(ds);
            db.setQueryTimeout(45);
            var stars=new Stars(db,new Dust(env),env);
            env.getPropertySources().addFirst(new MapPropertySource("experiment",Map.of("ASTRO_GAIA_FULL",true)));
            var gaia=new GaiaCatalogue(db,stars,env);
            var cfg=ObservatoryBusiness.DEFAULT;
            for(var t:cfg.telescopes())run(stars,gaia,t.apertureMm(),t.fieldWidthDeg(),1,3600);
            run(stars,gaia,ObservatoryBusiness.REFERENCE_APERTURE_MM,ObservationWorld.CLASSIC_FIELD_WIDTH_DEG,1,3600);
            run(stars,gaia,cfg.surveyApertureMm(),cfg.surveyFieldWidthDeg(),cfg.surveyNoiseFactor(),cfg.surveyMaxSeconds());
        }
    }

    private static void run(Stars stars,GaiaCatalogue gaia,double aperture,double width,double noise,double maxSeconds){
        double area=ObservatoryBusiness.collectingAreaRatio(aperture);
        var eye=new Stars.Eye(ZERO,ZERO,ZERO);
        for(int seconds:new int[]{60,600,3600}){
            if(seconds>maxSeconds)continue;
            var detector=new CatalogDetector(true,ObservationRules.FLUX_SIGMA.defaultValue()*noise,seconds*area,
                    Seeing.widthFactor(ObservationRules.SEEING_MEDIAN.defaultValue(),area));
            double depth=detector.limitingMagnitude();
            var rng=new SplittableRandom(144);
            long old=0,now=0,extra=0;
            for(var center:CENTERS){
                var aim=Sky.pointing(AXES,center[0],center[1]);
                var square=Sky.square(AXES,center[0],center[1],width);
                var candidates=gaia.candidates(eye,aim,width,16*YEAR,seconds,CatalogDetector.Band.G,depth,true);
                for(var s:stars.observe(candidates,eye,16*YEAR,Double.POSITIVE_INFINITY,square,Set.of())){
                    for(int i=0;i<REPEATS;i++){
                        Double magnitude=detector.measure(s.g(),depth,rng);
                        if(magnitude==null)continue;
                        now++;
                        if(s.source().index<0)extra++;
                        else if(magnitude<=ObservationWorld.LEGACY_MAX_MAG)old++;
                    }
                }
            }
            double n=CENTERS.length*REPEATS;
            System.out.printf(Locale.ROOT,"%.0fmm %ds depth=%.3f old=%.3f full=%.3f supplemental=%.3f%n",
                    aperture,seconds,depth,old/n,now/n,extra/n);
        }
    }
}
