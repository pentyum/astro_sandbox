package moe.pentyum.evernight.agent.astro;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static moe.pentyum.evernight.agent.astro.Photometry.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

class PhysicsTest {
    @Test void detectorDepthAndCompletenessFollowTheSameNoiseLaw(){
        var rule=new ObservationWorld.StationRule(ObservationWorld.Movement.fixed,0,0,false,true,true,true,1);
        var detector=new CatalogDetector(rule);
        assertEquals(.01,detector.sigma(1),1e-12);
        var longExposure=new CatalogDetector(rule,240);
        assertTrue(longExposure.sigma(1)<detector.sigma(1)/2);
        assertEquals(detector.sigma(0)/4,longExposure.sigma(0),1e-12);
        assertEquals(7.50515,CatalogDetector.limitingMagnitude(1,240),1e-5);
        assertEquals(8.5,CatalogDetector.limitingMagnitude(1,600),1e-12);
        double f6=Bands.flux(4);
        assertEquals(5,f6/detector.sigma(f6),1e-12);
        assertEquals(6,CatalogDetector.limitingMagnitude(1),1e-12);
        assertEquals(6.7741,CatalogDetector.limitingMagnitude(.5),1e-4);
        assertEquals(5.2044,CatalogDetector.limitingMagnitude(2),1e-4);
        assertEquals(Double.POSITIVE_INFINITY,CatalogDetector.limitingMagnitude(0));
        assertNull(CatalogDetector.reportedDepth(CatalogDetector.limitingMagnitude(0),false));
        var rng=new Random(41);
        double[] mags={5.8,6,6.2}, expected={.842,.5,.199};
        for(int i=0;i<mags.length;i++){
            int detections=0;
            for(int n=0;n<20000;n++){
                Double measured=detector.measure(mags[i],6,rng);
                if(measured!=null){assertTrue(measured<=6);detections++;}
            }
            assertEquals(expected[i],detections/20000.,.015);
        }
        assertNull(detector.measure(null,6,rng));
        var deterministic=new CatalogDetector(new ObservationWorld.StationRule(false,0,0,false));
        assertEquals(6,deterministic.measure(6.,6,rng));
        assertNull(deterministic.measure(6.00001,6,rng));
        for(double bad:List.of(-1d,101d,Double.NaN,Double.POSITIVE_INFINITY))
            assertThrows(org.springframework.web.server.ResponseStatusException.class,()->ObservationRules.FLUX_SIGMA.resolve(bad));
    }
    @Test void vCalibrationUsesSolarNormalizationAndBandIntegratedDustAndVelocity(){
        var solar=Bands.spectrum(5772);
        assertEquals(1,solar[3],1e-12);
        assertEquals(0,Bands.vExtinction(solar,0));
        assertTrue(Bands.vExtinction(solar,2)>Bands.vExtinction(solar,1));
        assertNotEquals(Bands.vExtinction(solar,1),Bands.vExtinction(Bands.spectrum(2300),1));
        assertTrue(solar[Bands.COUNT+3]>0);
    }
    private static Body object(String name,String type,double radius,double a){
        return new Body(name,name,type,"bary","generated","",1,radius,5772,4.67,5.03,4.21,type.equals("star")?1:0,a,.3,0,"#ffffff",null,new Spin(1,0,0,0,0,null,null),type.equals("star")?Bands.SUN_V:null,type.equals("star")?null:Ellipsoid.sphere(radius),null);
    }
    private static ObjectAt disc(String key,String kind,double distance,double radius,double az,double alt){
        return new ObjectAt(object(key,kind,distance*sin(radius),0),polar(az,alt).mul(distance),ZERO);
    }
    private static boolean daylight(ObjectAt... bodies){
        return Daylight.at(ZERO,Z,ZERO,null,List.of(bodies));
    }
    @Test void daylightUsesAllHostLimbsAndOnlyForegroundOcculters(){
        var primary=disc("a","star",1000,.02,0,.4);
        var companion=disc("b","star",2000,.01,1,.3);
        var darkCompanion=disc("b","star",2000,.01,1,-.2);
        var central=disc("moon","moon",100,.025,0,.4);
        var secondMoon=disc("m2","moon",80,.02,1,.3);
        assertTrue(daylight(primary));
        assertFalse(daylight(darkCompanion));
        assertFalse(daylight(primary,central));
        assertTrue(daylight(primary,disc("annular","moon",100,.0199999999,0,.4)));
        assertTrue(daylight(primary,disc("partial","moon",100,.0249,0,.405)));
        assertTrue(daylight(primary,disc("behind","planet",2000,.04,0,.4)));
        assertTrue(daylight(primary,central,companion));
        assertFalse(daylight(primary,central,darkCompanion));
        assertFalse(daylight(primary,central,companion,secondMoon));
        // A foreground star can eclipse its companion and still lights the station itself.
        assertTrue(daylight(primary,disc("bright","star",100,.025,0,.4)));
    }
    @Test void theHorizonAndOccultersCanTogetherHideTheLastLight(){
        assertTrue(daylight(disc("sun","star",1000,.02,0,-.0199999)));
        var rising=disc("sun","star",1000,.02,0,0);
        assertFalse(daylight(rising,disc("moon","moon",100,.0225,0,.01)));
        assertTrue(daylight(rising,disc("moon","moon",100,.0223,0,.01)));
    }
    @Test void severalMasksCanHideADiscOrLeaveASliverOrInteriorHole(){
        var star=disc("sun","star",1000,.02,0,0);
        double cover=acos(cos(.02)*cos(.01));
        for(double delta:new double[]{1e-9,-1e-9}){
            var bodies=List.of(star,disc("a","moon",80,cover+delta,.01,0),disc("b","moon",100,cover+delta,-.01,0));
            assertEquals(delta<0,Daylight.starVisible(ZERO,X,ZERO,null,bodies,star));
        }
        // Four disks cover the entire outer limb but leave the stellar centre exposed.
        var bodies=new ArrayList<ObjectAt>();bodies.add(star);
        for(Vec direction:List.of(Y,Z,Y.mul(-1),Z.mul(-1))){
            var centre=X.mul(cos(.015)).add(direction.mul(sin(.015)));
            bodies.add(new ObjectAt(object("m","moon",100*sin(.0149),0),centre.mul(100),ZERO));
        }
        assertTrue(Daylight.starVisible(ZERO,X,ZERO,null,bodies,star));
    }
    @Test void lightAndCoordinates(){
        assertEquals(499.004783836,AU_KM/C,1e-8);
        assertEquals(20.49,angle(X,aberrate(X,Y.mul(29.78)))/RAD*3600,.02);
        assertEquals(0.,gal(polar(266.4051*RAD,-28.936175*RAD)).lat(),.001);
        assertEquals(254.59,temp(1,.3,0),.02);
        var rising=disc("s","star",1000,.2,0,0);
        assertEquals(.5,Daylight.fraction(ZERO,Z,ZERO,null,List.of(rising),rising),1e-11);
    }
    @Test void keplerAndStation(){
        Orbit o=new Orbit(1e6,.3,0,0,0,0,20,"ecliptic");Axes f=new Axes(X,Y,Z);
        assertEquals(7e5,orbit(o,0,f).p().len(),1e-5);
        assertEquals(1.3e6,orbit(o,10*DAY,f).p().len(),1e-5);
        assertEquals(0,orbit(o,20*DAY,f).p().sub(orbit(o,0,f).p()).len(),1e-5);
        Body b=object("p","planet",6371,.4);Site s=site(b,State.ZERO_STATE,0,0,0,null);
        assertEquals(90,Sky.enu(s.east(),s).lon(),1e-9);assertEquals(90,Sky.enu(s.up(),s).lat(),1e-9);
        assertEquals(2*PI*6371/DAY,s.state().v().len(),1e-9);
    }
    @Test void targetAstrometryUsesObserverVelocityAndTheGaiaAbZeroPoint(){
        var s=object("sun","star",RS,0);
        var at=TargetAstrometry.local(s,X.mul(10*PC_KM),new Vec(-15,10*PC_KM*MAS/YEAR,0),4.67);
        assertEquals(10,at.distance_pc(),1e-12);assertEquals(-15,at.radial_velocity_kms());
        assertEquals(1,at.pm_l_cosb_masyr(),1e-12);assertEquals(0,at.pm_b_masyr());
        assertEquals(4.7836777774,at.absolute_g_ab(),1e-9);
        var p=object("p","planet",6000,.3);
        var near=TargetAstrometry.local(p,X.mul(AU_KM),ZERO,4.67);
        var far=TargetAstrometry.local(p,Z.mul(2*AU_KM),ZERO,4.67);
        assertEquals("H",near.absolute_kind());assertEquals(near.absolute_g_ab(),far.absolute_g_ab());
        assertNull(far.pm_l_cosb_masyr());
    }
    @Test void diskAndMultipleForegrounds(){
        // Two equal, very small disks one radius apart; compare to the analytic circular lens.
        var tiny=disc("s","star",1000,1e-5,0,0);
        var grazing=disc("m","moon",100,1e-5,1e-5,0);
        assertEquals(.608997781,visible(ZERO,tiny.p(),tiny.body().radiusKm(),List.of(tiny,grazing),tiny.body(),null),1e-8);
        Body light=object("s","star",100,.0),moon=object("m","moon",25,.2),other=object("o","moon",25,.2);
        var s=new ObjectAt(light,X.mul(10000),ZERO);var m=new ObjectAt(moon,X.mul(5000),ZERO);
        assertEquals(.75,visible(ZERO,s.p(),100,List.of(s,m),light,null),1e-4);
        assertEquals(.75,visible(ZERO,s.p(),100,List.of(s,m,new ObjectAt(other,m.p(),ZERO)),light,null),.015);
    }
    @Test void eclipsedMoonAndIndependentBinaryIllumination(){
        Body s1=object("a","star",RS,0),s2=object("b","star",RS,0),p=object("p","planet",70000,.2),m=object("m","moon",1000,.4);
        var a=new ObjectAt(s1,X.mul(AU_KM),ZERO);var b=new ObjectAt(s2,Y.mul(AU_KM),ZERO);
        var moon=new ObjectAt(m,ZERO,ZERO);var giant=new ObjectAt(p,X.mul(400000),ZERO);
        assertEquals(2,incomingBolometric(moon,List.of(a,b,moon)),1e-12);
        assertEquals(1,incomingBolometric(moon,List.of(a,b,moon,giant)),1e-12);
        assertEquals(0,incomingBolometric(moon,List.of(a,moon,giant)),1e-12);
        assertEquals(1/PI,lambert(PI/2),1e-12);
        var full=reflected(moon,X.mul(4e5),null,List.of(moon,a));
        var quarter=reflected(moon,Y.mul(4e5),null,List.of(moon,a));
        assertTrue(full.flux()[3]>0);
        assertEquals(1/PI,quarter.flux()[3]/full.flux()[3],1e-9);
        assertEquals(.5,quarter.phase(),1e-9);assertEquals(1/PI,quarter.flux()[0]/full.flux()[0],1e-9);
        var doubleLight=reflected(moon,new Vec(4e5,4e5,0),null,List.of(moon,a,b));
        var oneLight=reflected(moon,new Vec(4e5,4e5,0),null,List.of(moon,a));
        assertEquals(2,doubleLight.flux()[0]/oneLight.flux()[0],.01);
    }
}
