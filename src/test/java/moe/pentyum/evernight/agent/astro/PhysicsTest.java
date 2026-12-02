package moe.pentyum.evernight.agent.astro;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static moe.pentyum.evernight.agent.astro.Photometry.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

class PhysicsTest {
    private static Body object(String name,String type,double radius,double a){
        return new Body(name,name,type,"bary","generated","",1,radius,5772,4.67,5.03,4.21,type.equals("star")?1:0,a,.3,0,"#ffffff",null,new Spin(1,0,0,0,0,null,null));
    }
    @Test void lightAndCoordinates(){
        assertEquals(499.004783836,AU_KM/C,1e-8);
        assertEquals(20.49,angle(X,aberrate(X,Y.mul(29.78)))/RAD*3600,.02);
        assertEquals(0.,gal(polar(266.4051*RAD,-28.936175*RAD)).lat(),.001);
        assertEquals(254.59,temp(1,.3,0),.02);
        assertEquals(.5,Sky.horizonFraction(0,.2),1e-12);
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
        assertEquals(.608997781,1-overlap(1,1,1)/PI,1e-8);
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
        assertEquals(.5,quarter.phase(),1e-9);assertEquals(1/PI,quarter.flux()[0]/full.flux()[0],1e-9);
        var doubleLight=reflected(moon,new Vec(4e5,4e5,0),null,List.of(moon,a,b));
        var oneLight=reflected(moon,new Vec(4e5,4e5,0),null,List.of(moon,a));
        assertEquals(2,doubleLight.flux()[0]/oneLight.flux()[0],.01);
    }
}
