package moe.pentyum.evernight.agent.astro;

import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static java.lang.Math.*;
import static org.junit.jupiter.api.Assertions.*;

class SeeingTest {
    private static WorldStore.Game game(long seed,double mass,Seeing.Config seeing){
        var body=new SystemModel.Body("p1","测试天体","planet","primary","generated","",mass,6371,0,0,0,0,0,0,0,0,"",null,null);
        var world=new SystemModel.World(seed,"host","",body.key(),false,List.of(),List.of(body));
        var rule=new WorldStore.StationRule(WorldStore.Movement.coordinates,0,0,false,false,true,true,1,true,false,null,true,1,null,seeing);
        return new WorldStore.Game(world,rule);
    }
    private static double sample(WorldStore.Game game,double lat,double lon){
        return Seeing.at(game,new WorldStore.Coordinates(lat,lon));
    }
    @Test void commonSurfaceHandlesPolesWrappingVacuumAndDisabledGames(){
        var cfg=new Seeing.Config(15,1.5,.4,5);
        var world=game(9731,1,cfg);
        assertEquals(sample(world,90,160),sample(world,90,-60));
        assertEquals(sample(world,-43,180),sample(world,-43,-180));
        assertEquals(sample(world,-43,45),sample(world,-43,405));
        assertEquals(sample(world,89.999999,0),sample(world,89.999999,160),1e-5);
        assertEquals(0,sample(game(9731,.01,cfg),36,160));
        assertEquals(2,sample(game(9731,1,new Seeing.Config(5,2,0,5)),36,160));
        assertNull(Seeing.at(game(9731,1,null),new WorldStore.Coordinates(0,0)));
    }
    @Test void angularCorrelationLengthControlsTheLogField(){
        var seeds=new Random(27);
        for(double length:new double[]{3,45}){
            var cfg=new Seeing.Config(length,1.5,.4,5);
            double variance=0,covariance=0,near=0,mean=0;
            int count=1200;
            for(int i=0;i<count;i++){
                var game=game(seeds.nextLong(),1,cfg);
                double a=log(sample(game,0,0)/cfg.medianArcsec())/cfg.logScatter();
                double b=log(sample(game,0,length)/cfg.medianArcsec())/cfg.logScatter();
                double c=log(sample(game,0,length/10)/cfg.medianArcsec())/cfg.logScatter();
                variance+=a*a;covariance+=a*b;near+=a*c;mean+=a;
            }
            assertEquals(0,mean/count,.1);
            assertEquals(1,variance/count,.12);
            assertEquals(exp(-1),covariance/variance,.08);
            assertTrue(near/variance>.95);
        }
    }
    @Test void filmMapUsesTheObservedSurfaceAndPreservesConstantAndAbsentFields(){
        var cfg=new Seeing.Config(15,1.5,.4,5);
        var world=game(9731,1,cfg);
        var map=Seeing.surfaceMap(world);
        assertTrue(map.minimum()>0 && map.maximum()>map.minimum());
        assertEquals(map.width()*map.height(),map.levels().length);
        for(int y:new int[]{0,83,179,map.height()-1}){
            for(int x:new int[]{0,124,411,map.width()-1}){
                double value=sample(world,90-(y+.5)*180/map.height(),-180+(x+.5)*360/map.width());
                int level=Byte.toUnsignedInt(map.levels()[y*map.width()+x]);
                assertEquals(255*log(value/map.minimum())/log(map.maximum()/map.minimum()),level,.500001);
            }
        }
        assertNull(Seeing.surfaceMap(game(9731,1,null)));
        var vacuum=Seeing.surfaceMap(game(9731,.01,cfg));
        assertEquals(0,vacuum.minimum());assertEquals(0,vacuum.maximum());
        var uniform=Seeing.surfaceMap(game(9731,1,new Seeing.Config(15,2,0,5)));
        assertEquals(2,uniform.minimum());assertEquals(2,uniform.maximum());
    }
    @Test void seeingWidensTheImageAndChangesTheFiveSigmaDepthConsistently(){
        double width=Seeing.widthFactor(2d,1);
        assertEquals(1,Seeing.widthFactor(0d,16));assertEquals(1,Seeing.widthFactor(null,1));
        assertTrue(width>1);assertTrue(Seeing.widthFactor(2d,16)>width);
        var vacuum=new CatalogDetector(true,1,60,1);
        var air=new CatalogDetector(true,1,60,width);
        assertTrue(air.sigma(.1)>vacuum.sigma(.1));
        assertTrue(air.limitingMagnitude()<vacuum.limitingMagnitude());
        double flux=Bands.flux(air.limitingMagnitude()-CatalogDetector.REFERENCE_MAG);
        assertEquals(5,flux/air.sigma(flux),1e-10);
    }
}
