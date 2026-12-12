package moe.pentyum.evernight.agent.astro;

import java.util.random.RandomGenerator;
import static java.lang.Math.*;

/** Single-band catalogue photometry for one effective exposure. Flux is unity at magnitude 2. */
final class CatalogDetector {
    enum Band {
        G, BP, RP, V;
        @com.fasterxml.jackson.annotation.JsonCreator
        static Band parse(String name){return valueOf(name);}

        Double magnitude(Sky.Row row){
            return switch(this){
                case G -> Double.valueOf(row.mag_g());
                case BP -> row.mag_bp();
                case RP -> row.mag_rp();
                case V -> row.mag_v();
            };
        }
    }
    static final double REFERENCE_MAG = 2, DETECTION_SNR = 5;
    // Fit the shot and read variances to S/N 100 at mag 2 and S/N 5 at mag 6 for the default 1%.
    private static final double F6 = Bands.flux(6-REFERENCE_MAG);
    static final double SHOT = (1-pow(F6/(DETECTION_SNR*.01),2))/(1-F6);
    static final double REFERENCE_SECONDS=60;
    private final double relativeExposure;
    private final double fraction;
    private final boolean scatter;
    private final double readVariance;

    CatalogDetector(ObservationWorld.StationRule rule){
        this(rule,REFERENCE_SECONDS);
    }
    CatalogDetector(ObservationWorld.StationRule rule,double seconds){
        this(rule.photometricNoise(),rule.fluxNoisePercent(),seconds,1);
    }
    CatalogDetector(boolean enabled,double percent,double effectiveSeconds,double widthFactor){
        relativeExposure=effectiveSeconds/REFERENCE_SECONDS;
        fraction=percent/100;
        scatter=enabled && fraction>0;
        readVariance=(1-SHOT)*widthFactor*widthFactor;
    }
    double sigma(double flux){return fraction*sqrt(SHOT*flux*relativeExposure+readVariance)/relativeExposure;}
    double limitingMagnitude(){return limitingMagnitude(fraction,relativeExposure,readVariance);}

    static double limitingMagnitude(double percent){
        return limitingMagnitude(percent,REFERENCE_SECONDS);
    }
    static double limitingMagnitude(double percent,double seconds){
        return limitingMagnitude(percent/100,seconds/REFERENCE_SECONDS,1-SHOT);
    }
    private static double limitingMagnitude(double fraction,double relativeExposure,double readVariance){
        // Solve the same S/N equation used by sigma(), including the PSF-dependent read noise.
        double k=DETECTION_SNR*fraction;
        if(k==0)return Double.POSITIVE_INFINITY;
        double half=k*SHOT/2;
        double threshold=k*(half+hypot(half,sqrt(readVariance)));
        return REFERENCE_MAG+Bands.mag(threshold/relativeExposure);
    }
    // JSON cannot represent infinite depth. A null depth denotes zero model variance.
    static Double reportedDepth(double depth,boolean legacy){
        if(legacy)return min(ObservationWorld.LEGACY_MAX_MAG,depth);
        return Double.isFinite(depth)?depth:null;
    }
    double candidateGLimit(Band band,double limit){
        // A red/blue brightening or an upward noise fluctuation can admit a source faint in true G.
        return band==Band.G && !scatter?limit:Double.POSITIVE_INFINITY;
    }
    Double measure(Double truth,double limit,RandomGenerator rng){
        if(truth==null||!Double.isFinite(truth))return null;
        double magnitude=truth;
        if(scatter){
            double f=Bands.flux(truth-REFERENCE_MAG);
            double observed=f+sigma(f)*rng.nextGaussian();
            if(!(observed>0))return null;
            magnitude=REFERENCE_MAG+Bands.mag(observed);
        }
        return magnitude<=limit?Double.valueOf(magnitude):null;
    }
}
