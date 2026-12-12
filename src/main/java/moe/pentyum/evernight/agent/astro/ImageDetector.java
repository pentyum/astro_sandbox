package moe.pentyum.evernight.agent.astro;

import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.random.RandomGenerator;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;
import static moe.pentyum.evernight.agent.astro.CatalogDetector.*;

/** One shutter. The seed and the source model never enter the public product. */
final class ImageDetector {
    static final int SIZE=2048, FULL_WELL=65535;
    private static final double FWHM=2*sqrt(2*log(2));

    record Camera(Exposure.Pointing pointing, Band band, double start, double seconds, double aperture,
                  Double seeing, double pixelScale, double fwhm, double zeroJy, double jyPerElectron,
                  double readNoise, boolean noise, double sourceDepth){
        static Camera of(Exposure.Pointing pointing,Band band,double start,double seconds,double area,
                         Double seeing,boolean random,double percent,double noiseFactor){
            double scale=toDegrees(2*tan(pointing.fieldWidthDeg()*RAD/2)/SIZE)*3600;
            double width=Seeing.widthFactor(seeing,area);
            double optical=Seeing.REFERENCE_FWHM_ARCSEC*width/sqrt(area);
            double fwhm=hypot(2, optical/scale);
            // Solve the catalogue variance for electrons and read noise in a matched PSF.
            // With noise disabled retain a finite reference gain and saturation level.
            double p=(percent>0?percent:ObservationRules.FLUX_SIGMA.defaultValue()*noiseFactor)/100;
            double reference=1/(SHOT*p*p);
            double read=reference*p*sqrt(1-SHOT)*width/sqrt(ImagePlane.noisePixels(fwhm/FWHM));
            double zero=zeroPoint(band);
            double gain=zero*Bands.flux(REFERENCE_MAG)*REFERENCE_SECONDS/(reference*area*seconds);
            if(!(gain>0)||!Double.isFinite(read))throw Validation.bad("当前测光参数超出图像数值范围");
            double depth=new CatalogDetector(false,p*100,seconds*area,width).limitingMagnitude();
            return new Camera(pointing,band,start,seconds,ObservatoryBusiness.REFERENCE_APERTURE_MM*sqrt(area),
                    seeing,scale,fwhm,zero,gain,read,random&&percent>0,depth);
        }
        // Gaia DR3 calibration table 5.4, plus Bessell V as the Johnson V passband approximation.
        private static double zeroPoint(Band band){
            return switch(band){
                case G -> 3631*Bands.flux(TargetAstrometry.G_AB_OFFSET);
                case BP -> 3631*Bands.flux(25.3540-25.3385);
                case RP -> 3631*Bands.flux(25.1040-24.7479);
                case V -> 3630.22;
            };
        }
    }
    record Product(Measurement.Image info,byte[] fits){}
    private final Camera camera;
    private final ImagePlane plane;
    private final RandomGenerator rng;
    private final double jitter;
    private final Map<String,Spot> spots=new HashMap<>();
    private Sky.Square field;

    ImageDetector(Camera camera,double positionSigmaArcsec,RandomGenerator rng){
        this.camera=camera;
        this.rng=rng;
        this.jitter=positionSigmaArcsec/camera.pixelScale();
        plane=new ImagePlane(SIZE,camera.fwhm()/FWHM);
    }
    double searchWidth(){
        double margin=6*(camera.fwhm()/FWHM+jitter);
        return 2*toDegrees(atan(tan(camera.pointing().fieldWidthDeg()*RAD/2)*(1+2*margin/SIZE)));
    }
    void open(Sky.Square field){this.field=field;}
    double sourceDepth(){return camera.sourceDepth();}

    // Nearby-in-time samples of a stationary source share a stamp. Moving sources leave
    // a track on the shutter-open basis, never on the rotating horizontal axes.
    private final class Spot {
        final double dx=jitter==0?0:jitter*rng.nextGaussian(),dy=jitter==0?0:jitter*rng.nextGaussian();
        double x,y,r,total;
        ReflectedImage.Frame resolved;
        double reflectedFlux;
        int samples;
        // Keep Simpson flux weights at every epoch. For large disks group consecutive
        // samples into time bins and trace the shape at a representative epoch.
        void reflect(ReflectedImage.Frame frame,double light){
            int batch=frame.batchSize(camera.seconds());
            if(samples==0||samples==batch/2)resolved=frame;
            samples++;
            reflectedFlux+=light;
            if(samples>=batch)flushReflection();
        }
        void flushReflection(){
            if(resolved!=null){
                ReflectedImage.render(plane,field,resolved,dx,dy,camera.band(),reflectedFlux);
                resolved=null;
                samples=0;
                reflectedFlux=0;
            }
        }
        void add(double u,double v,double radius,double light){
            if(total>0 && max(max(abs(u-x),abs(v-y)),abs(radius-r))>.03)flush();
            total+=light;
            x+=(u-x)*light/total;
            y+=(v-y)*light/total;
            r+=(radius-r)*light/total;
        }
        void flush(){
            plane.add(x+dx,y+dy,r,total);
            total=0;
        }
    }
    void sample(SystemModel.Site site,Sky.Row row,double weight){
        sample(site,row,weight,null);
    }
    void sample(SystemModel.Site site,Sky.Row row,double weight,Photometry.Reflection reflection){
        Double mag=camera.band().magnitude(row);
        if(mag==null||!Double.isFinite(mag))return;
        Vec ray=Sky.pointing(site,row.az_deg(),row.alt_deg());
        double depth=ray.dot(field.aim());
        if(depth<=0)return;
        double factor=SIZE/(2*field.slope()*depth),center=(SIZE-1)*.5;
        double x=center+factor*ray.dot(field.right()),y=center+factor*ray.dot(field.up());
        double radius=row.angular_diameter_arcsec()/(2*camera.pixelScale());
        double light=camera.zeroJy()*Bands.flux(mag)*weight;
        if(!(light>0)||!Double.isFinite(light))return;
        double guard=6*(camera.fwhm()/FWHM+jitter);
        if(reflection!=null){
            var frame=ReflectedImage.frame(reflection,site.state().v(),x,y,depth,SIZE/(2*field.slope()));
            if(frame.extent()>=.75){
                if(frame.overlaps(SIZE,guard))spots.computeIfAbsent(row.id(),id->new Spot()).reflect(frame,light);
                return;
            }
        }
        double margin=radius+guard;
        if(x < -margin||y < -margin||x>SIZE+margin||y>SIZE+margin)return;
        spots.computeIfAbsent(row.id(),id->new Spot()).add(x,y,radius,light);
    }
    Product finish(){
        for(var spot:spots.values()){spot.flush();spot.flushReflection();}
        var image=new FitsImage(camera);
        double[] flux=plane.finish();
        for(int i=0;i<flux.length;i++){
            double electrons=flux[i]/camera.jyPerElectron();
            if(camera.noise())electrons=poisson(electrons,rng);
            boolean clipped=electrons>=FULL_WELL;
            double signal=min(FULL_WELL,electrons);
            if(camera.noise())signal+=camera.readNoise()*rng.nextGaussian();
            image.set(i,signal*camera.jyPerElectron(),clipped);
        }
        byte[] data=image.bytes();
        return new Product(new Measurement.Image(SIZE,SIZE,camera.pixelScale(),camera.fwhm(),camera.zeroJy(),
                camera.jyPerElectron(),camera.noise()?camera.readNoise():0,FULL_WELL,image.saturated(),data.length,
                HexFormat.of().formatHex(Digests.hash(data))),data);
    }

    // Exact product algorithm for faint pixels, transformed rejection (PTRS) for bright ones.
    static double poisson(double mean,RandomGenerator rng){
        if(mean<=0)return 0;
        if(mean<10){
            double bound=exp(-mean),p=rng.nextDouble();
            int k=0;
            while(p>bound){k++;p*=rng.nextDouble();}
            return k;
        }
        if(mean>2*FULL_WELL)return FULL_WELL; // far beyond any representable probability of falling below full well
        double b=.931+2.53*sqrt(mean),a=-.059+.02483*b;
        double inv=1.1239+1.1328/(b-3.4),vr=.9277-3.6224/(b-2);
        for(;;){
            double u=rng.nextDouble()-.5,v=rng.nextDouble(),s=.5-abs(u);
            if(s==0)continue;
            double k=floor((2*a/s+b)*u+mean+.43);
            if(s>=.07&&v<=vr)return k;
            if(k<0||(s<.013&&v>s))continue;
            if(log(v*inv/(a/(s*s)+b))<=-mean+k*log(mean)-logFactorial(k))return k;
        }
    }
    private static double logFactorial(double k){
        if(k<12){
            double f=1;
            for(int i=2;i<=k;i++)f*=i;
            return log(f);
        }
        double inv=1/k;
        return (k+.5)*log(k)-k+.5*log(2*PI)+inv*(1.0/12-inv*inv*(1.0/360-inv*inv/1260));
    }
}
