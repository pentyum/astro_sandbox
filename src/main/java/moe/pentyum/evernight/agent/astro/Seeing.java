package moe.pentyum.evernight.agent.astro;

import java.util.Random;
import static java.lang.Math.*;

/** Site climatology at zenith and 500 nm. Coordinates are fixed to the surface, not the sky. */
final class Seeing {
    record Config(double correlationDeg,double medianArcsec,double logScatter,double escapeThresholdKms){}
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

    private static Field field(WorldStore.Game game){
        Config config=game.rule().seeing();
        if(config==null)return null;
        var world=game.world();
        if(world.isEarth(world.stationKey()))return null; // Earth is available for free browsing only.
        var body=world.station();
        if(body.star()||body.escapeKms()<config.escapeThresholdKms)return new Field(0,0,0,new Mode[0],body.surface());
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

    static Double at(WorldStore.Game game,WorldStore.Coordinates site){
        var field=field(game);
        return field==null?null:field.at(site.lat(),site.lon());
    }

    // Cell centres, north to south and west to east. Levels encode log(FWHM) between the sampled extrema.
    record SurfaceMap(int width,int height,double minimum,double maximum,byte[] levels,Ellipsoid shape){}
    static SurfaceMap surfaceMap(WorldStore.Game game){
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
