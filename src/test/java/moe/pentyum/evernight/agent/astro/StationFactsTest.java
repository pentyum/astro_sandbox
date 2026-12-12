package moe.pentyum.evernight.agent.astro;

import java.util.List;
import org.junit.jupiter.api.Test;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static org.junit.jupiter.api.Assertions.*;

class StationFactsTest {
    private static Body body(String key,String kind,String parent,double orbitDays,double spinDays,double tilt,double precession){
        Orbit orbit=new Orbit(1e7,0,0,0,0,0,orbitDays,"ecliptic");
        return new Body(key,key,kind,parent,"generated","",1,6371,0,0,0,0,0,.3,.3,0,"",orbit,
                new Spin(spinDays,tilt,0,0,precession,null,null));
    }
    private static StationFacts facts(Body station,Body... parents){
        var list=new java.util.ArrayList<>(List.of(parents));list.add(station);
        return StationFacts.at(new World(1,"host","Test",station.key(),false,List.of(),list),null,0);
    }
    @Test void fixedPoleAndRotationSense(){
        var s=facts(body("p","planet","bary",360,1,23,0));
        assertEquals(23,s.obliquityDeg(),1e-9);
        assertEquals(360./359,s.meanSolarDayDays(),1e-10);
        assertEquals(360,s.tropicalYearDays(),1e-9);
        assertEquals(9.82,s.gravityMs2(),.02);
        assertEquals(5.51,s.densityGcm3(),.02);
        var r=facts(body("p","planet","bary",360,-2,5,0));
        assertEquals(175,r.obliquityDeg(),1e-9);assertEquals("逆行",r.spinDirection());
        assertEquals(1/(.5+1./360),r.meanSolarDayDays(),1e-10);
    }
    @Test void moonUsesParentYearAndMovingEquinox(){
        var planet=body("p","planet","bary",400,1,15,0);
        var moon=body("m","moon","p",20,20,12,-10);
        var f=facts(moon,planet);
        assertEquals("p",f.orbitCentre());assertEquals(400,f.siderealYearDays());
        double year=1/(1./400+1./3652.5);
        assertEquals(year,f.tropicalYearDays(),1e-8);
        assertEquals(1/(1./20-1/year),f.meanSolarDayDays(),1e-8);
    }
    @Test void degeneraciesHaveNoInventedPeriods(){
        var locked=facts(body("p","planet","bary",10,10,0,0));
        assertNull(locked.meanSolarDayDays());assertNull(locked.tropicalYearDays());
        assertNull(facts(body("p","planet","bary",10,2,90,0)).meanSolarDayDays());
    }
    @Test void fixedCoordinatesAndEquivalentLongitudes(){
        var rule=new ObservationWorld.StationRule(false,31.5,-31,false);
        assertEquals(rule.resolve(null,null),rule.resolve(31.5,329.0));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->rule.resolve(30.,null));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->rule.resolve(null,-30.));
        assertEquals(10.,new ObservationWorld.StationRule(true,0,0,false).resolve(10.,20.).lat());
    }
}
