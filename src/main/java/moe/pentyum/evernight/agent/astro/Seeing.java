package moe.pentyum.evernight.agent.astro;

import java.util.Random;
import static java.lang.Math.*;

/** Site climatology at zenith and 500 nm. Coordinates are fixed to the surface, not the sky. */
final class Seeing {
    record Config(double correlationDeg,double medianArcsec,double logScatter,double escapeThresholdKms){}
    private static final int MODES=96;
    private static final double REFERENCE_FWHM_ARCSEC=toDegrees(1.028*500e-9/.1)*3600; // 100 mm

    static Double at(WorldStore.Game game,WorldStore.Coordinates site){
        Config config=game.rule().seeing();
        if(config==null)return null;
        var world=game.world();
        if(world.isEarth(world.stationKey()))return null; // Earth is available for free browsing only.
        var body=world.station();
        if(body.star()||body.escapeKms()<config.escapeThresholdKms)return 0d;
        if(config.logScatter==0)return config.medianArcsec;

        // Random Fourier features for an isotropic Gaussian covariance on the unit sphere.
        // At the configured great-circle angle the chordal covariance falls to exp(-1).
        Vec position=abs(site.lat())==90?Vec.Z.mul(signum(site.lat())):
                Vec.polar(toRadians((site.lon()%360+360)%360),toRadians(site.lat()));
        double frequency=sqrt(2)/(2*sin(toRadians(config.correlationDeg)/2));
        var random=new Random(world.salt() ^ (0x9e3779b97f4a7c15L*body.key().hashCode()));
        double field=0;
        for(int i=0;i<MODES;i++){
            Vec wave=new Vec(random.nextGaussian(),random.nextGaussian(),random.nextGaussian());
            double phase=frequency*wave.dot(position);
            field+=random.nextGaussian()*cos(phase)+random.nextGaussian()*sin(phase);
        }
        return config.medianArcsec*exp(config.logScatter*field/sqrt(MODES));
    }

    // FWHM of the blurred image relative to the same telescope in vacuum.
    static double widthFactor(Double seeingArcsec,double collectingAreaRatio){
        if(seeingArcsec==null||seeingArcsec==0)return 1;
        return hypot(1,seeingArcsec*sqrt(collectingAreaRatio)/REFERENCE_FWHM_ARCSEC);
    }
}
