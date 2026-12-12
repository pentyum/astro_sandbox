package moe.pentyum.evernight.agent.astro;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

class SurfaceDaylightTest {
    private static final Spin SPIN=new Spin(1,0,0,0,0,null,null);
    private static Body sun(String key,double luminosity,Orbit orbit){
        return new Body(key,key,"star","bary","generated","",333000,695700,5772,
                4.67+Bands.mag(luminosity),5.03,4.21,luminosity,0,0,0,"",orbit,SPIN);
    }
    private static Orbit orbit(double km,double mean){
        return new Orbit(km,0,0,0,0,mean,365,"ecliptic");
    }
    private static Body solid(String key,String kind,String parent,double radius,double albedo,Orbit orbit){
        return new Body(key,key,kind,parent,"generated","",1,radius,270,0,0,0,0,albedo,albedo,0,"",orbit,SPIN);
    }
    private static SurfaceDaylight sky(String station,Body... bodies){
        return new SurfaceDaylight(new World(1,"SUN","test",station,true,List.of(),List.of(bodies)),null,0);
    }
    private static double cutoff(SurfaceDaylight field,Vec normal){
        double lo=0,hi=2;
        for(int j=0;j<32;j++){
            double mid=(hi+lo)*.5;
            if(field.isDay(normal,mid))lo=mid;else hi=mid;
        }
        return (lo+hi)*.5;
    }
    @Test void plutoAphelionAndFullPerijoveJupiterBracketTheThreshold(){
        var sun=sun("primary",1,null);
        var pluto=solid("p","planet","primary",1188,.5,orbit(49.3*AU_KM,0));
        var plutoSky=sky("p",sun,pluto);
        assertEquals(1/(49.3*49.3),cutoff(plutoSky,X.mul(-1)),1e-7);
        assertTrue(plutoSky.isDay(X.mul(-1),SurfaceDaylight.THRESHOLD));
        assertFalse(plutoSky.isDay(polar(2*Math.PI/3,0),SurfaceDaylight.THRESHOLD));
        var jupiter=solid("j","planet","primary",71492,.52,orbit(4.95*AU_KM,0));
        var europa=solid("e","moon","j",1561,.67,orbit(664600,180));
        var onEuropa=sky("e",sun,jupiter,europa);
        double full=cutoff(onEuropa,X);
        assertTrue(full>2e-4 && full<2.5e-4,"full Jupiter "+full);
        assertFalse(onEuropa.isDay(X,SurfaceDaylight.THRESHOLD));
        var larger=solid("j","planet","primary",100000,.72,jupiter.orbit());
        var bright=sky("e",sun,larger,europa);
        assertTrue(bright.isDay(X,SurfaceDaylight.THRESHOLD));
        var map=bright.grid(SurfaceDaylight.THRESHOLD);
        int pixel=(map.height()/2)*map.width();
        assertEquals(1,(map.dayBits()[pixel/8]>>>(pixel%8))&1);
        assertFalse(sky("e",sun,solid("j","planet","primary",100000,0,jupiter.orbit()),europa).isDay(X,SurfaceDaylight.THRESHOLD));
    }
    @Test void twoIndividuallyDimStarsCanLightTheSameGroundTogether(){
        var a=sun("a",.00024,orbit(AU_KM,0));
        var b=sun("b",.00024,orbit(AU_KM,40));
        var station=solid("p","planet","bary",1000,0,null);
        Vec up=polar(20*RAD,0);
        assertFalse(sky("p",a,station).isDay(up,SurfaceDaylight.THRESHOLD));
        assertFalse(sky("p",b,station).isDay(up,SurfaceDaylight.THRESHOLD));
        assertTrue(sky("p",a,b,station).isDay(up,SurfaceDaylight.THRESHOLD));
        assertFalse(sky("p",a,b,station).isDay(up.mul(-1),SurfaceDaylight.THRESHOLD));
    }

    @Test void aPartiallyVisiblePhotosphereCanBeTooDimAndAnUncoveredLimbCanLightTheHorizon(){
        var sun=sun("primary",1,null);
        var station=solid("station","moon","planet",1000,0,orbit(400000,0));
        // At ten AU an annulus with about one percent of the apparent disk falls below the threshold.
        // Place the occulter's centre on the observer/Sun line, testing the substellar site.
        double d=10*AU_KM;
        double coverRadius=695700d*(400000-1000)/(d+400000-1000);
        var orbit=new Orbit(d,0,0,0,0,0,1e8,"ecliptic");
        var annular=sky("station",sun,solid("planet","planet","primary",coverRadius*.995,0,orbit),station);
        double light=cutoff(annular,X.mul(-1));
        assertTrue(light>0 && light<SurfaceDaylight.THRESHOLD,"annular irradiance "+light);
        assertTrue(sky("station",sun,solid("planet","planet","primary",coverRadius*.8,0,orbit),station)
                .isDay(X.mul(-1),SurfaceDaylight.THRESHOLD));
        var earth=solid("station","planet","primary",6371,0,orbit(AU_KM,0));
        var horizon=sky("station",sun,earth);
        assertTrue(horizon.isDay(Y,SurfaceDaylight.THRESHOLD));
        assertFalse(horizon.isDay(polar(88*RAD,0),SurfaceDaylight.THRESHOLD));
    }

    @Test void archivedRoomsKeepGeometricRulesAndCopiesGetTheNewThreshold(){
        var mapper=tools.jackson.databind.json.JsonMapper.builder().build();
        var current=ObservationRules.startingAt(null,0,0);
        var stored=(tools.jackson.databind.node.ObjectNode)mapper.valueToTree(current);
        stored.remove("daylightThreshold");
        var old=mapper.treeToValue(stored,ObservationWorld.StationRule.class);
        assertNull(old.forAgent().daylightThreshold());
        assertEquals(SurfaceDaylight.THRESHOLD,old.forNewMatch().forAgent().daylightThreshold());
        assertTrue(AgentRulebook.read(old.forAgent(),"physics").lines().toString().contains("几何可见性"));
        assertTrue(AgentRulebook.read(current.forAgent(),"physics").lines().toString().contains("反射光相加"));
    }
}
