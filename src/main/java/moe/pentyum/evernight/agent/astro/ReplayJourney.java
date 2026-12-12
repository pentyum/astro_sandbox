package moe.pentyum.evernight.agent.astro;

import java.util.TreeSet;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.ObservationWorld.*;

// The recording and the movie follow the same central section, including multi-lap moves.
record ReplayJourney(Coordinates start,Coordinates end,double bearing,SurfaceTrack track,double travelAngle,double finalPhase) {
    static ReplayJourney between(Coordinates start,Coordinates end,SurfaceMove move,Ellipsoid shape){
        if(move!=null){
            if(move.distanceKm()==0)return null;
            var track=SurfaceTrack.directed(shape,start,move.bearingDeg());
            double phase=track.phase(move.distanceKm()),turns=floor(move.distanceKm()/track.arc(2*PI));
            return new ReplayJourney(start,end,move.bearingDeg(),track,min(Double.MAX_VALUE,turns*(2*PI)+phase),phase);
        }
        double lat=toRadians(start.lat()),lon=toRadians(IEEEremainder(start.lon(),360));
        Vec normal=Vec.polar(lon,lat),u=shape.stretch(normal).unit();
        Vec to=shape.stretch(Vec.polar(toRadians(end.lon()),toRadians(end.lat()))).unit();
        double arc=Vec.angle(u,to);
        if(arc<=toRadians(1e-9))return null;
        Vec tangent=shape.stretch(to.sub(u.mul(to.dot(u))));
        Vec east=new Vec(-sin(lon),cos(lon),0);
        double bearing=u.cross(to).len()<1e-14?0:toDegrees(atan2(tangent.dot(east),tangent.dot(normal.cross(east))));
        return new ReplayJourney(start,end,bearing,SurfaceTrack.directed(shape,start,bearing),arc,arc);
    }
    TreeSet<Double> phases(){
        double span=min(travelAngle,2*PI);
        int segments=max(1,(int)ceil(span/toRadians(20)));
        var phases=new TreeSet<Double>();
        for(int i=0;i<segments;i++)phases.add(span*i/segments);
        phases.add(span);phases.add(finalPhase);
        return phases;
    }
    Coordinates site(double phase){
        if(phase==0||phase==2*PI)return start;
        if(phase==finalPhase)return end;
        return track.site(phase);
    }
}
