package moe.pentyum.evernight.agent.astro;

import java.util.Random;
import java.util.List;
import com.fasterxml.jackson.annotation.JsonInclude;
import static java.lang.Math.*;

/** Site climatology at zenith and 500 nm. Coordinates are fixed to the surface, not the sky. */
final class Seeing {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Config(double correlationDeg,double medianArcsec,double logScatter,Double escapeThresholdKms,Thermal thermal){
        Config {
            if((thermal==null)==(escapeThresholdKms==null))throw new IllegalArgumentException("需要唯一的大气判定模型");
        }
    }
    record Thermal(double temperatureFactor,double maxEscapeFluxPpm){}
    private static final double ATOMIC_MASS_KG=1.66053906892e-27, BOLTZMANN=1.380649e-23;
    record Gas(String symbol,String name,double massU){}
    static final List<Gas> GASES=List.of(new Gas("H₂","氢气",2.01588),new Gas("He","氦气",4.002602),
            new Gas("N₂","氮气",28.0134),new Gas("O₂","氧气",31.9988),new Gas("CO₂","二氧化碳",44.0095));
    record GasResult(Gas gas,Double lambda,double escapeFluxPpm,boolean retained){}
    private static final int MODES=96;
    private static final double REFERENCE_FWHM_ARCSEC=toDegrees(1.028*500e-9/.1)*3600; // 100 mm

    private record Mode(Vec wave,double cosine,double sine){}
    private record Field(double median,double scatter,double frequency,Mode[] modes,Ellipsoid shape){
        double at(double lat,double lon){
            if(modes.length==0)return median;
            Vec position=abs(lat)==90?Vec.Z.mul(signum(lat)):Vec.polar(toRadians((lon%360+360)%360),toRadians(lat));
            if(!shape.spherical())position=shape.position(position).unit();
            double sum=0;
            for(var mode:modes){
                double phase=frequency*mode.wave.dot(position);
                sum+=mode.cosine*cos(phase)+mode.sine*sin(phase);
            }
            return median*exp(scatter*sum/sqrt(MODES));
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Atmosphere(double gmKm3s2,double radiusKm,double escapeKms,Double thresholdKms,
                      Double referenceK,Double exobaseK,List<GasResult> gases,boolean present){}

    // Jeans flux divided by the total outward Maxwellian number flux at the same temperature.
    static GasResult retention(Gas gas,double escapeKms,double temperatureK,double maxFluxPpm){
        double speed=escapeKms*1000;
        double lambda=speed==0?0:gas.massU()*ATOMIC_MASS_KG*speed*speed/(2*BOLTZMANN*temperatureK);
        double ppm=Double.isInfinite(lambda)?0:1e6*exp(log1p(lambda)-lambda);
        return new GasResult(gas,Double.isInfinite(lambda)?null:lambda,ppm,ppm<=maxFluxPpm);
    }

    static Atmosphere atmosphere(ObservationWorld.Game game){
        var body=game.world().station();
        var config=game.rule().seeing();
        if(config==null||game.world().isEarth(body.key())||body.star())return null;
        double speed=body.escapeKms();
        double gm=SystemModel.GM_EARTH*body.massEarth(),radius=body.surface().volumeRadius();
        if(config.thermal()==null){
            double cutoff=config.escapeThresholdKms();
            return new Atmosphere(gm,radius,speed,cutoff,null,null,null,speed>=cutoff);
        }
        var thermal=config.thermal();
        double reference=game.referenceTemperaturesK().get(body.key());
        double temperature=reference*thermal.temperatureFactor();
        var gases=GASES.stream().map(gas->retention(gas,speed,temperature,thermal.maxEscapeFluxPpm())).toList();
        return new Atmosphere(gm,radius,speed,null,reference,temperature,gases,gases.stream().anyMatch(GasResult::retained));
    }

    private static Field field(ObservationWorld.Game game){
        Config config=game.rule().seeing();
        if(config==null)return null;
        var world=game.world();
        var body=world.station();
        var assessment=atmosphere(game);
        if(assessment==null)return null;
        if(!assessment.present())return new Field(0,0,0,new Mode[0],body.surface());
        if(config.logScatter==0)return new Field(config.medianArcsec,0,0,new Mode[0],body.surface());

        // Random Fourier features for an isotropic Gaussian covariance on the unit sphere.
        // At the configured great-circle angle the chordal covariance falls to exp(-1).
        double frequency=sqrt(2)/(2*sin(toRadians(config.correlationDeg)/2));
        var random=new Random(world.salt() ^ (0x9e3779b97f4a7c15L*body.key().hashCode()));
        Mode[] modes=new Mode[MODES];
        for(int i=0;i<MODES;i++){
            Vec wave=new Vec(random.nextGaussian(),random.nextGaussian(),random.nextGaussian());
            modes[i]=new Mode(wave,random.nextGaussian(),random.nextGaussian());
        }
        return new Field(config.medianArcsec,config.logScatter,frequency,modes,body.surface());
    }

    static Double at(ObservationWorld.Game game,ObservationWorld.Coordinates site){
        var field=field(game);
        return field==null?null:field.at(site.lat(),site.lon());
    }

    // Cell centres, north to south and west to east. Levels encode log(FWHM) between the sampled extrema.
    record SurfaceMap(int width,int height,double minimum,double maximum,byte[] levels,Ellipsoid shape){}
    static SurfaceMap surfaceMap(ObservationWorld.Game game){
        var field=field(game);
        if(field==null)return null;
        if(field.modes.length==0)return new SurfaceMap(1,1,field.median,field.median,new byte[]{0},field.shape);
        int width=720,height=360;
        double[] values=new double[width*height];
        double low=Double.POSITIVE_INFINITY,high=0;
        for(int y=0;y<height;y++){
            double lat=90-(y+.5)*180/height;
            for(int x=0;x<width;x++){
                double value=field.at(lat,-180+(x+.5)*360/width);
                values[y*width+x]=value;
                low=min(low,value);
                high=max(high,value);
            }
        }
        byte[] levels=new byte[values.length];
        if(high>low){
            double logLow=log(low),scale=255/(log(high)-logLow);
            for(int i=0;i<values.length;i++)levels[i]=(byte)round((log(values[i])-logLow)*scale);
        }
        return new SurfaceMap(width,height,low,high,levels,field.shape);
    }

    // FWHM of the blurred image relative to the same telescope in vacuum.
    static double widthFactor(Double seeingArcsec,double collectingAreaRatio){
        if(seeingArcsec==null||seeingArcsec==0)return 1;
        return hypot(1,seeingArcsec*sqrt(collectingAreaRatio)/REFERENCE_FWHM_ARCSEC);
    }
}
