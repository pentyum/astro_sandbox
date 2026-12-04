package moe.pentyum.evernight.agent.astro;

import java.util.TreeSet;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.WorldStore.*;

// Geometry for replaying a recorded move at its requested epoch, before the shutter opens.
record ReplayJourney(Coordinates start, Coordinates end, double bearing, double radius, double distance) {
    static ReplayJourney between(Coordinates start, Coordinates end, SurfaceMove move, double radius){
        if(move!=null)
            return move.distanceKm()>0 ? new ReplayJourney(start,end,move.bearingDeg(),radius,move.distanceKm()) : null;
        double lat=toRadians(start.lat()),lon=toRadians(IEEEremainder(start.lon(),360));
        Vec from=Vec.polar(lon,lat),to=Vec.polar(toRadians(IEEEremainder(end.lon(),360)),toRadians(end.lat()));
        double arc=Vec.angle(from,to);
        if(arc<=toRadians(1e-9))return null;
        Vec east=new Vec(-sin(lon),cos(lon),0),north=Vec.polar(lon,lat+PI/2);
        double bearing=from.cross(to).len()<1e-14?0:toDegrees(atan2(to.dot(east),to.dot(north)));
        return new ReplayJourney(start,end,bearing,radius,arc*radius);
    }
    double travelAngle(){return distance/radius;}
    double finalPhase(){return (distance%(2*PI*radius))/radius;}

    // One circuit covers even a multi-lap route. Include the exact archived destination.
    TreeSet<Double> phases(){
        double span=min(travelAngle(),2*PI);
        int segments=max(1,(int)ceil(span/toRadians(20)));
        var phases=new TreeSet<Double>();
        for(int i=0;i<segments;i++)phases.add(span*i/segments);
        phases.add(span);phases.add(finalPhase());
        return phases;
    }
    Coordinates site(double phase){
        if(phase==0||phase==2*PI)return start;
        if(phase==finalPhase())return end;
        return new SurfaceMove(bearing,phase*radius).destination(start,radius);
    }
}
