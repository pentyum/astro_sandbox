package moe.pentyum.evernight.agent.astro;

import java.util.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static moe.pentyum.evernight.agent.astro.Vec.*;
import static moe.pentyum.evernight.agent.astro.CatalogDetector.Band;
import static org.junit.jupiter.api.Assertions.*;

class ImageDetectorTest {
    private static final SystemModel.Site AXES=new SystemModel.Site(null,Y,X,Z);
    private static final Exposure.Pointing POINT=new Exposure.Pointing(0,0,1,null,2d);
    private static Sky.Row star(String key,double az,double alt,double mag){
        return new Sky.Row(key,az,alt,mag,null,null,null,0,null,null,null);
    }
    private static ImageDetector.Camera camera(boolean noise){
        return ImageDetector.Camera.of(POINT,Band.G,0,60,1,null,noise,1,1);
    }

    @Test void modeIsSavedAndOldGamesRemainCatalogues(){
        var json=JsonMapper.builder().build();
        var rule=ObservationRules.startingAt(json.readValue("{\"observationMode\":\"image\"}",GameOptions.class),0,0);
        assertTrue(rule.imaging());
        assertEquals(ObservationWorld.Mode.image,rule.forAgent().observationMode());
        assertTrue(json.readValue(json.writeValueAsString(rule),ObservationWorld.StationRule.class).forNewMatch().imaging());
        var legacy=(tools.jackson.databind.node.ObjectNode)json.valueToTree(rule);
        legacy.remove("observationMode");
        assertFalse(json.treeToValue(legacy,ObservationWorld.StationRule.class).imaging());
        assertFalse(ObservationRules.startingAt(null,0,0).imaging());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->ObservationRules.startingAt(
                json.readValue("{\"observationMode\":\"both\"}",GameOptions.class),0,0));
    }

    @Test void subpixelFluxConservationAndEdgeClipping(){
        var p=new ImagePlane(64,1);
        p.add(31.12,22.39,0,7);
        p.add(44,47,3,11);
        assertEquals(18,Arrays.stream(p.finish()).sum(),1e-5);
        var edge=new ImagePlane(64,1);
        edge.add(-.5,22,0,1);
        assertEquals(.5,Arrays.stream(edge.finish()).sum(),1e-6);
        var limb=new ImagePlane(64,1);
        limb.add(-.5,22,4,1);
        assertEquals(.5,Arrays.stream(limb.finish()).sum(),1e-5);
        var wings=new ImagePlane(64,1);
        wings.add(-4,22,3,1);
        assertTrue(Arrays.stream(wings.finish()).sum()>0);
        var shift=new ImagePlane(64,1);
        shift.add(20.2,27.45,0,1);
        var f=shift.finish();
        double xx=0,yy=0;
        for(int i=0;i<f.length;i++){xx+=i%64*f[i];yy+=i/64*f[i];}
        assertEquals(20.2,xx,1e-5);
        assertEquals(27.45,yy,1e-5);
    }

    @Test void candidateGuardKeepsMovingAndNearSourcesAndFallsBackBeyondItsBounds(){
        var origin=new Stars.Eye(ZERO,ZERO,ZERO);
        var far=new Stars.Star();far.d=Double.POSITIVE_INFINITY;far.u=X.mul(-1);far.proper=ZERO;
        var near=new Stars.Star();near.d=.05;near.p=far.u.mul(near.d);near.v=ZERO;
        var moving=new Stars.Star();moving.d=far.d;moving.u=far.u;moving.proper=Y;
        var center=new Stars.Star();center.d=far.d;center.u=X;center.proper=ZERO;
        var sources=List.of(far,near,moving,center);
        var cover=Stars.tracked(sources,origin,X,1,0,3600);
        assertEquals(List.of(near,moving,center),cover.at(origin));
        assertSame(sources,cover.at(new Stars.Eye(Y,ZERO,ZERO)));
        assertSame(sources,cover.at(new Stars.Eye(ZERO,X.mul(.01*C),ZERO)));
    }

    @Test void fluxCalibrationSubthresholdLightAndTracking(){
        var c=camera(false);
        var detector=new ImageDetector(c,0,new SplittableRandom(101));
        detector.open(Sky.square(AXES,0,0,2));
        // The same inertial ray appears at a different azimuth after the site rotates.
        detector.sample(AXES,star("faint",0,0,9),.5);
        detector.sample(new SystemModel.Site(null,X.mul(-1),Y,Z),star("faint",270,0,9),.5);
        detector.sample(AXES,star("outside",2,1,2),1);
        var product=detector.finish();
        byte[] raw=product.fits();
        assertEquals(0,raw.length%2880);
        var header=new String(raw,0,2880,StandardCharsets.US_ASCII);
        assertTrue(header.contains("BUNIT   = 'Jy'"));
        assertTrue(header.contains("END "));
        assertFalse(header.contains("faint"));
        var buf=ByteBuffer.wrap(raw);
        double sum=0;
        for(int i=0;i<2048*2048;i++)sum+=buf.getFloat(2880+i*4);
        assertEquals(9,Bands.mag(sum/c.zeroJy()),1e-5);
        assertTrue(buf.getFloat(2880+4*(1023*2048+1023))>sum*.1);
        assertEquals(0,product.info().saturatedPixels());
        assertEquals(HexFormat.of().formatHex(Digests.hash(raw)),product.info().sha256());
    }

    @Test void poissonStatisticsAndCalibratedReadNoise(){
        var rng=new SplittableRandom(108);
        for(double mean:new double[]{.3,9,10,100,50000}){
            double sum=0,squares=0;
            int n=80000;
            for(int i=0;i<n;i++){
                double x=ImageDetector.poisson(mean,rng);
                assertTrue(x>=0 && x==Math.floor(x));
                sum+=x;squares+=(x-mean)*(x-mean);
            }
            assertEquals(mean,sum/n,5*Math.sqrt(mean/n));
            assertEquals(mean,squares/n,mean*.03);
        }
        var c=camera(true);
        double effectiveRead=c.readNoise()*Math.sqrt(ImagePlane.noisePixels(c.fwhm()/Math.sqrt(8*Math.log(2))));
        double limit=c.zeroJy()*Bands.flux(6)/c.jyPerElectron();
        assertEquals(5,limit/Math.sqrt(limit+effectiveRead*effectiveRead),1e-8);
        var detector=new ImageDetector(c,0,rng);
        detector.open(Sky.square(AXES,0,0,2));
        detector.sample(AXES,star("hot",0,0,-8),1);
        var product=detector.finish();
        var data=ByteBuffer.wrap(product.fits());
        long clipped=0;
        int mask=product.fits().length-(int)Math.ceil(2048*2048/2880.)*2880;
        for(int i=0;i<2048*2048;i++)if(data.get(mask+i)==1)clipped++;
        assertTrue(clipped>0);
        assertEquals(clipped,product.info().saturatedPixels());
        assertEquals(1,data.get(mask+1023*2048+1023));
        double sum=0,var=0;
        int count=100000;
        for(int i=0;i<count;i++){
            double e=data.getFloat(2880+i*4)/c.jyPerElectron();
            sum+=e;var+=e*e;
        }
        assertEquals(0,sum/count,c.readNoise()*.02);
        assertEquals(c.readNoise(),Math.sqrt(var/count),c.readNoise()*.015);
    }
}
