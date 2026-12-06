package moe.pentyum.evernight.agent.astro;

import java.util.List;
import org.junit.jupiter.api.Test;
import static java.lang.Math.*;
import static org.junit.jupiter.api.Assertions.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static moe.pentyum.evernight.agent.astro.Photometry.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

class OccultationTest {
    private static final Axes FIXED=new Axes(X,Y,Z);
    private static ObjectAt object(String kind,Ellipsoid shape,Vec centre,Axes axes){
        var body=new Body(kind,kind,kind,"bary","generated","",1,shape.volumeRadius(),5772,1,1,1,1,.5,.5,0,"",null,null).withShape(shape);
        return new ObjectAt(body,centre,ZERO,axes);
    }
    private static ObjectAt star(double slope){return object("star",Ellipsoid.sphere(100*slope/hypot(1,slope)),Z.mul(100),null);}
    private static double fraction(ObjectAt source,ObjectAt... masks){
        var bodies=new java.util.ArrayList<>(List.of(masks));bodies.add(source);
        return visible(ZERO,source.p(),source.diskRadius(source.p()),bodies,source.body(),null);
    }
    @Test void concentricEllipseHasThePerspectiveAreaAndCorrectInternalContacts(){
        double z=10,c=6,s=.3;
        var source=star(s);
        var small=object("moon",new Ellipsoid(2,1,.5),Z.mul(z),FIXED);
        assertEquals(1-2/(s*s*(z*z-.25)),fraction(source,small),2e-9);
        // Polar axis towards the observer. Orient the long axis across the short axis of the image.
        var axes=new Axes(Z,X,Y);
        double contact=s*sqrt(z*z-c*c);
        for(double delta:new double[]{-1e-8,0,1e-8}){
            var moon=object("moon",new Ellipsoid(c,4,contact+delta),Z.mul(z),axes);
            var all=List.of(source,moon);
            assertEquals(delta<0,Daylight.starVisible(ZERO,Z,ZERO,null,all,source),"internal contact "+delta);
            assertEquals(delta<0,fraction(source,moon)>0);
        }
    }
    @Test void longAxisExternalGrazingChangesWithOrientationAndViewpoint(){
        var source=star(.04);var shape=new Ellipsoid(3,.8,.6);
        var along=X.rz(.61);var across=Y.rz(.61);
        var axes=new Axes(along,across,Z);
        // A line through the observer of slope s is tangent when its distance in the scaled body frame is one.
        double contact=10*.04+hypot(3,.6*.04);
        for(double delta:new double[]{-1e-5,0,1e-5}){
            var centre=Z.mul(10).add(along.mul(contact+delta));
            var moon=object("moon",shape,centre,axes);
            assertEquals(delta<0,fraction(source,moon)<1,"external contact "+delta);
            assertEquals(1,fraction(source,object("moon",shape,centre,new Axes(across,along.mul(-1),Z))));
        }
        var moon=object("moon",shape,Z.mul(10).add(along.mul(contact+.1)),axes);
        assertEquals(1,fraction(source,moon));
        assertTrue(visible(along.mul(.2),source.p(),source.body().radiusKm(),List.of(source,moon),source.body(),null)<1);
        assertEquals(1,fraction(source,object("moon",shape,Z.mul(130),axes)));
    }
    @Test void pointRaysRespectDepthAndBothApparentAxes(){
        var moon=object("moon",new Ellipsoid(3,1,.7),Z.mul(10),FIXED);
        assertEquals(0,visible(ZERO,new Vec(25,0,100),0,List.of(moon),null,null));
        assertEquals(1,visible(ZERO,new Vec(0,15,100),0,List.of(moon),null,null));
        assertEquals(1,visible(ZERO,Z.mul(9),0,List.of(moon),null,null));
        assertEquals(0,visible(ZERO,Z.mul(9.5),0,List.of(moon),null,null));
    }
    @Test void movingShortAxisReachesFirstAndSecondContactAtTheirAnalyticTangencies(){
        var source=star(.05);
        var orientation=new Axes(Y,X.mul(-1),Z);
        // Centre moves from x=3 towards x=0 at 1 km/s. In the xz section the two
        // stellar limb rays have slopes ±0.05 and the occulting ellipse has radii 2 and 1.
        for(boolean total:new boolean[]{false,true}){
            double lo=0,hi=3;
            for(int i=0;i<44;i++){
                double t=(lo+hi)/2;
                var moon=object("moon",new Ellipsoid(4,2,1),new Vec(3-t,0,10),orientation);
                double light=fraction(source,moon);
                if(total?light==0:light<1)hi=t;else lo=t;
            }
            assertEquals(3-hypot(2,.05)+(total?.5:-.5),hi,2e-8);
        }
    }
    @Test void anEllipsoidalSourceCanBeTotallyCoveredOrLeaveTwoTips(){
        var source=object("planet",new Ellipsoid(5,2,1),Z.mul(100),FIXED);
        var mask=object("moon",new Ellipsoid(1,.4,.2),Z.mul(20),FIXED);
        assertEquals(0,fraction(source,mask));
        assertTrue(fraction(source,object("moon",new Ellipsoid(1,.4,.2),Z.mul(20),new Axes(Y,X.mul(-1),Z)))>.1);
    }
    @Test void twoFlattenedMoonsCanCoverTheStarTogetherAndTheHorizonCanHideTheRest(){
        var source=star(.04);var shape=new Ellipsoid(.6,.3,.2);var axes=new Axes(Y,X.mul(-1),Z);
        var right=object("moon",shape,new Vec(.17,0,10),axes);
        var left=object("moon",shape,new Vec(-.17,0,10),axes);
        assertTrue(fraction(source,left)>0);assertTrue(fraction(source,right)>0);
        assertEquals(0,fraction(source,left,right));
        assertFalse(Daylight.starVisible(ZERO,X,ZERO,null,List.of(source,right),source));
        assertTrue(Daylight.starVisible(ZERO,X,ZERO,null,List.of(source,left),source));
        var raised=Occultation.Horizon.at(X,Y.mul(25).add(X.mul(3)));
        for(double h:new double[]{-.00002,-.00001,0,.00001,.00002}){
            Vec ray=new Vec(h,.01,1).unit();
            assertEquals(aberrate(ray,Y.mul(25).add(X.mul(3))).dot(X)>0,raised.above(ray));
        }
    }
    @Test void tiltedNearFieldFluxAgreesWithIndependentRaySurfaceIntersections(){
        var s=star(.35);
        var axes=new Axes(X.rotate(Y,.8).rz(.37),Y.rz(.37),Z.rotate(Y,.8).rz(.37));
        var m=object("moon",new Ellipsoid(3,1.4,.7),new Vec(.9,.4,6),axes);
        Vec up=new Vec(.5,1,-.015).unit(),velocity=new Vec(3,25,-10);
        double observed=Daylight.fraction(ZERO,up,velocity,null,List.of(s,m),s);
        int hits=0,total=0,n=600;
        for(int i=0;i<n;i++)for(int j=0;j<n;j++){
            double x=(2*i+1.)/n-1,y=(2*j+1.)/n-1;
            if(x*x+y*y>1)continue;
            total++;
            Vec ray=new Vec(.35*x,.35*y,1);
            if(aberrate(ray.unit(),velocity).dot(up)<=0)continue;
            Vec v=m.body().shape().unscale(m.fixed(ray)),q=m.body().shape().unscale(m.fixed(m.p()));
            double b=q.dot(v),discriminant=b*b-v.dot(v)*(q.dot(q)-1);
            if(b<=0||discriminant<0)hits++;
        }
        assertEquals((double)hits/total,observed,3e-4);
    }
    @Test void reflectedThinRimSurvivesWhenNoFullDiskSampleWouldLandOnIt(){
        var source=object("planet",new Ellipsoid(2,1,.8),Z.mul(100),FIXED);
        var light=object("star",Ellipsoid.sphere(1),Z.mul(-2000),null);
        var tinyRim=object("moon",new Ellipsoid(.4,.19999999,.16),Z.mul(20),FIXED);
        var foreground=List.of(source,tinyRim);
        double remaining=fraction(source,tinyRim);
        assertTrue(remaining>0 && remaining<1e-6);
        var result=reflected(source,ZERO,ZERO,null,List.of(source,light),foreground,null);
        assertTrue(result.flux()[0]>0);
        assertTrue(result.phase()>.99);
    }
}
