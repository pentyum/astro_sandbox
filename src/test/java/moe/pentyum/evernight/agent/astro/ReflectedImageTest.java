package moe.pentyum.evernight.agent.astro;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.CatalogDetector.Band;
import static moe.pentyum.evernight.agent.astro.Photometry.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;
import static org.junit.jupiter.api.Assertions.*;

class ReflectedImageTest {
    private static final int N=257,M=N/2;
    private static final Sky.Square CAMERA=new Sky.Square(X,Y,Z,tan(RAD));
    private static final ObjectAt MOON=body("moon",1737,X.mul(384400),.12);
    private static ObjectAt body(String kind,double radius,Vec at,double albedo){
        boolean star=kind.equals("star");
        var b=new Body(kind,kind,kind,"bary","generated","",1,radius,5772,4.67,5.03,4.21,
                star?1:0,albedo,0,0,"",null,null,Bands.SUN_V,star?null:Ellipsoid.sphere(radius),null);
        return new ObjectAt(b,at,ZERO);
    }
    private static ObjectAt sun(Vec direction){
        return body("star",RS,MOON.p().add(direction.unit().mul(AU_KM)),0);
    }
    private static Reflection phase(Vec direction){
        return reflection(MOON,ZERO,ZERO,null,List.of(MOON,sun(direction)),List.of(MOON),null);
    }
    private static double[] draw(Reflection reflection,Sky.Square camera,double dx){
        var plane=new ImagePlane(N,.9);
        var frame=ReflectedImage.frame(reflection,ZERO,M,M,1,N/(2*camera.slope()));
        ReflectedImage.render(plane,camera,frame,dx,0,Band.G,1);
        return plane.finish();
    }
    private static double[] draw(Reflection reflection){
        var pixels=draw(reflection,CAMERA,0);
        assertEquals(1,Arrays.stream(pixels).sum(),1e-6);
        return pixels;
    }
    private static double pixel(double[] pixels,int x,int y){return pixels[(M+y)*N+M+x];}
    private static double centroidX(double[] pixels){
        double sum=0;
        for(int i=0;i<pixels.length;i++)sum+=pixels[i]*(i%N-M);
        return sum;
    }

    @Test void lambertPhaseAndBrightLimbFollowEachLampInDetectorCoordinates(){
        var full=phase(X.mul(-1));
        var face=draw(full);
        assertEquals(0,centroidX(face),.01);
        assertTrue(pixel(face,0,0)>1.35*pixel(face,25,0));
        var half=phase(Y);
        var right=draw(half);
        assertEquals(1/PI,half.total().flux()[0]/full.total().flux()[0],1e-9);
        assertTrue(centroidX(right)>18);
        assertEquals(0,pixel(right,-10,0),1e-14);
        var left=draw(phase(Y.mul(-1)));
        assertEquals(-centroidX(right),centroidX(left),.01);
        var rotated=draw(half,new Sky.Square(X,Z,Y.mul(-1),CAMERA.slope()),0);
        assertTrue(pixel(rotated,0,-20)>0);
        assertEquals(0,pixel(rotated,0,20),1e-14);
        var crescent=draw(phase(X.add(Y)));
        assertTrue(centroidX(crescent)>centroidX(right)+6);
        assertEquals(0,pixel(crescent,10,0),1e-14);
        assertEquals(0,phase(X).total().flux()[0]);
    }

    @Test void unresolvedCrescentWidthAndGrazingOccultationKeepTheirLight(){
        var fine=draw(phase(X.add(Y.mul(.01))));
        assertTrue(centroidX(fine)>15);
        var occulter=body("moon",MOON.boundRadius()*.49999999,MOON.p().mul(.5),0);
        var remaining=reflection(MOON,ZERO,ZERO,null,List.of(MOON,sun(X.mul(-1))),List.of(MOON,occulter),null);
        assertTrue(remaining.total().flux()[0]>0);
        var thin=draw(remaining);
        assertEquals(0,pixel(thin,0,0),1e-12);
    }

    @Test void masksShadowsAndHorizonRemoveLocalLight(){
        var sun=sun(X.mul(-1));
        var blocker=body("moon",500,X.mul(192200),0);
        var mask=draw(reflection(MOON,ZERO,ZERO,null,List.of(MOON,sun),List.of(MOON,blocker),null));
        assertEquals(0,pixel(mask,0,0),1e-15);
        assertTrue(pixel(mask,24,0)>0);
        var eclipsing=body("moon",780,MOON.p().sub(X.mul(8000)),0);
        var shadow=draw(reflection(MOON,ZERO,ZERO,null,List.of(MOON,sun,eclipsing),List.of(MOON),null));
        assertEquals(0,pixel(shadow,0,0),1e-15);
        assertTrue(pixel(shadow,24,0)>0);
        var rising=draw(reflection(MOON,ZERO,ZERO,null,List.of(MOON,sun),List.of(MOON),new Occultation.Horizon(Z,0)));
        assertEquals(0,pixel(rising,0,-15),1e-15);
        assertTrue(pixel(rising,0,15)>0);
    }

    @Test void projectedEllipsoidAndClippingAreNotRenormalizedIntoTheFrame(){
        var target=new ObjectAt(MOON.body().withShape(new Ellipsoid(1737,1500,800)),MOON.p(),ZERO,new Axes(X,Y,Z));
        var full=reflection(target,ZERO,ZERO,null,List.of(target,sun(X.mul(-1))),List.of(target),null);
        var ellipse=draw(full);
        assertTrue(pixel(ellipse,22,0)>0);
        assertEquals(0,pixel(ellipse,0,22),1e-15);
        assertEquals(.5,Arrays.stream(draw(full,CAMERA,-M-.5)).sum(),1e-5);
        var close=draw(full,new Sky.Square(X,Y,Z,.0007),0);
        assertTrue(Arrays.stream(close).sum()<.2);
        assertTrue(pixel(close,0,0)>0);
    }

    @Test void onlyDistantSecondaryTransitsCanReuseOneVisibilityFactor(){
        var planet=body("planet",70000,MOON.p().add(Y.mul(7e8)),.5);
        var satellite=body("moon",1600,planet.p().sub(Y.mul(670000)),0);
        var transit=SurfaceLight.from(MOON,planet,70000,1,List.of(MOON,planet,satellite));
        assertEquals(1,transit.masks().size());
        var far=transit.distantReflection(MOON);
        assertTrue(far.masks().isEmpty());
        assertTrue(far.power()<1&&far.power()>.99);
        var near=body("moon",700,MOON.p().add(Y.mul(10000)),0);
        var shadow=SurfaceLight.from(MOON,planet,70000,1,List.of(MOON,planet,near));
        assertSame(shadow,shadow.distantReflection(MOON));
    }

    @Test void independentSunsAndReflectedLightIlluminateTheNightSide(){
        var right=sun(Y);
        var left=sun(Y.mul(-1));
        var both=draw(reflection(MOON,ZERO,ZERO,null,List.of(MOON,left,right),List.of(MOON),null));
        assertEquals(0,centroidX(both),.02);
        assertTrue(pixel(both,20,0)>10*pixel(both,0,0));
        var other=body("planet",20000,MOON.p().sub(Y.mul(150000)),.7);
        var angled=sun(Y.sub(X.mul(.5)));
        var isolated=draw(reflection(MOON,ZERO,ZERO,null,List.of(MOON,angled),List.of(MOON),null));
        var bounce=draw(reflection(MOON,ZERO,ZERO,null,List.of(MOON,angled,other),List.of(MOON),null));
        assertEquals(0,pixel(isolated,-24,0),1e-14);
        assertTrue(pixel(bounce,-24,0)>1e-8);
    }

    // Controlled camera experiment. Change only the direction of a solar lamp at 1 AU.
    @Test void calibratedFitsTracksPhaseAndPreservesIntegratedPhotometry()throws Exception{
        var station=body("planet",6371,X.mul(-6371),.3).body();
        var world=new World(1,"SUN","phase test",station.key(),true,List.of(),List.of(station,MOON.body()));
        var site=new Site(State.ZERO_STATE,Y,Z,X);
        var detectorPointing=new Exposure.Pointing(0,90,1,null,2d);
        var camera=ImageDetector.Camera.of(detectorPointing,Band.G,0,1,1,null,false,1,1);
        var sky=new Sky(null,null);
        String dir=System.getenv("ASTRO_PHASE_DIR");
        for(int angle:new int[]{0,60,90,135,-90,180})checkFrame(angle,false,camera,world,station,site,sky,dir);
        checkFrame(30,true,camera,world,station,site,sky,dir);
    }

    private void checkFrame(int angle,boolean eclipse,ImageDetector.Camera camera,World world,Body station,
                            Site site,Sky sky,String dir)throws Exception{
        Vec direction=new Vec(-cos(angle*RAD),sin(angle*RAD),0);
        ObjectAt star=sun(direction);
        var incident=new ArrayList<>(List.of(MOON,star));
        if(eclipse)incident.add(body("moon",760,MOON.p().add(direction.mul(45000)).add(Z.mul(360)),0));
        var obs=new Sky.Observation(world,station,site,ZERO,null,0,List.of(MOON),
                Map.of(MOON.body().key(),incident),Map.of());
        var image=new ImageDetector(camera,0,new SplittableRandom(4));
        image.open(Sky.square(site,0,90,2));
        var catalog=new ArrayList<Sky.Row>();
        sky.local(obs,ray->true,Double.POSITIVE_INFINITY,null,catalog::add);
        sky.localSamples(obs,ray->true,Double.POSITIVE_INFINITY,null,
                (row,geometry)->image.sample(site,row,1,geometry));
        var product=image.finish();
        assertEquals(0,product.info().saturatedPixels());
        var data=ByteBuffer.wrap(product.fits());
        data.position(2880);
        if(eclipse){
            assertEquals(0,data.getFloat(2880+4*((1024-55)*2048+1024+133)));
            assertTrue(data.getFloat(2880+4*(1024*2048+1024))>0);
        }
        double total=0,left=0;
        for(int y=0;y<2048;y++)for(int x=0;x<2048;x++){
            double pixel=data.getFloat();
            total+=pixel;
            if(x<1024)left+=pixel;
        }
        if(angle==180){
            assertTrue(catalog.isEmpty());
            assertEquals(0,total);
        }else{
            assertEquals(1,catalog.size());
            assertEquals(catalog.getFirst().mag_g(),Bands.mag(total/camera.zeroJy()),1e-5);
            if(angle==90)assertTrue(left/total<.001);
            if(angle==-90)assertTrue(left/total>.999);
        }
        if(dir!=null){
            Files.createDirectories(Path.of(dir));
            String name=eclipse?"eclipse":angle<0?"opposite":"phase-"+angle;
            Files.write(Path.of(dir,name+".fits"),product.fits());
        }
    }
}
