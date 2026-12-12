package moe.pentyum.evernight.agent.astro;

import static java.lang.Math.*;
import static org.junit.jupiter.api.Assertions.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static moe.pentyum.evernight.agent.astro.ObservationWorld.*;
import org.junit.jupiter.api.Test;

class EllipsoidTest {
    @Test void normalLatitudeDeterminesTheHorizonAndOffsetDeterminesTheVelocity(){
        var shape=new Ellipsoid(13,11.4,9.1);
        var spin=new Spin(1,0,0,0,0,0.,90.);
        var body=new Body("p","p","moon","bary","catalogue","",1,11,0,0,0,0,0,0,0,0,"",null,spin).withShape(shape);
        var at=site(body,State.ZERO_STATE,0,45,30,null);
        var axes=bodyAxes(body,0,poleFrame(body,0,null));
        var normal=Vec.polar(toRadians(30),toRadians(45));
        var point=shape.position(normal);
        assertEquals(1,shape.unscale(point).len(),1e-14);
        assertEquals(0,axes.apply(point).sub(at.state().p()).len(),1e-13);
        assertEquals(0,Vec.angle(axes.apply(shape.normal(point)),at.up()),1e-14);
        assertTrue(Vec.angle(at.up(),at.state().p())>.2);
        assertEquals(0,at.up().dot(at.north()),1e-14);
        var next=site(body,State.ZERO_STATE,.01,45,30,null);
        assertEquals(0,next.state().p().sub(at.state().p()).mul(100).sub(at.state().v()).len(),1e-9);
    }
    @Test void distancesAndReplayFollowTheSamePhysicalEllipse(){
        var shape=new Ellipsoid(13,11.4,9.1);
        var start=new Coordinates(34,179);
        var move=new SurfaceMove(78.,90.); // more than one circuit
        var end=move.destination(start,shape);
        var route=ReplayJourney.between(start,end,move,shape);
        var track=route.track();
        assertEquals(90,track.arc(route.finalPhase())+track.arc(2*PI),1e-11);
        assertEquals(end,route.site(route.finalPhase()));
        Vec initial=shape.position(Vec.polar(toRadians(start.lon()),toRadians(start.lat())));
        Vec along=shape.stretch(track.v()).unit(),east=Vec.polar(toRadians(start.lon()+90),0);
        Vec n=shape.normal(initial);
        assertEquals(0,n.dot(along),1e-13);
        assertEquals(78,toDegrees(atan2(along.dot(east),along.dot(n.cross(east)))),1e-12);
        var near=ReplayJourney.between(start,end,null,shape);
        assertEquals(0,Vec.angle(Vec.polar(toRadians(end.lon()),toRadians(end.lat())),
                shape.unscale(near.track().u().mul(cos(near.finalPhase())).add(near.track().v().mul(sin(near.finalPhase()))))),1e-12);
        var earth=new Ellipsoid(6378.1366,6378.1366,6356.7519);
        assertEquals(90,new SurfaceMove(90.,earth.aKm()*PI/2).destination(new Coordinates(0,0),earth).lon(),1e-10);
    }
    @Test void catalogueDiameterUsesTheAreaOfTheProjectedEllipse(){
        var shape=new Ellipsoid(13,11.4,9.1);
        var body=new Body("p","p","moon","bary","catalogue","",1,11,0,0,0,0,0,0,0,0,"",null,null).withShape(shape);
        var o=new Photometry.ObjectAt(body,Vec.ZERO,Vec.ZERO,new Axes(Vec.X,Vec.Y,Vec.Z));
        assertEquals(sqrt(13*11.4),o.diskRadius(Vec.Z),1e-13);
        assertEquals(sqrt(11.4*9.1),o.diskRadius(Vec.X),1e-13);
    }
}
