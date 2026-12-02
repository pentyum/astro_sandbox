package moe.pentyum.evernight.agent.astro;

import java.util.*;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Photometry.ObjectAt;
import static moe.pentyum.evernight.agent.astro.SystemModel.Body;
import static moe.pentyum.evernight.agent.astro.Vec.*;

/** Daylight is the existence of an exposed patch on any host star above the local horizon. */
final class Daylight {
    record Disc(Vec centre,double radius) {
        boolean covers(Disc other){return angle(centre,other.centre)+other.radius<=radius;}
        boolean covers(Vec point){return angle(centre,point)<=radius;}
    }

    static boolean at(Vec observer,Vec up,Vec velocity,Body station,List<ObjectAt> bodies) {
        for (var source:bodies) {
            if (!source.body().star() || source.body()==station) continue;
            if (starVisible(observer,up,velocity,station,bodies,source)) return true;
        }
        return false;
    }

    static boolean starVisible(Vec observer,Vec up,Vec velocity,Body station,List<ObjectAt> bodies,ObjectAt source) {
        Vec ray=source.p().sub(observer);
        double distance=ray.len();
        Disc star=apparent(ray,distance,source.body().radiusKm(),velocity);
        double height=asin(bound(star.centre.dot(up),-1,1));
        if (height+star.radius<=0) return false;
        var masks=new ArrayList<Disc>();
        if (height<star.radius) masks.add(new Disc(up.mul(-1),PI/2));
        for (var body:bodies) {
            if (body.body()==source.body() || body.body()==station) continue;
            Vec sight=body.p().sub(observer);
            double range=sight.len();
            if (range>=distance || range<=body.body().radiusKm()) continue;
            var disc=apparent(sight,range,body.body().radiusKm(),velocity);
            if (angle(star.centre,disc.centre)<star.radius+disc.radius) masks.add(disc);
        }
        return exposed(star,masks);
    }

    private static Disc apparent(Vec ray,double distance,double radius,Vec velocity) {
        return new Disc(aberrate(ray.unit(),velocity),asin(bound(radius/distance,0,1)));
    }

    static boolean exposed(Disc star,List<Disc> masks) {
        for (var mask:masks) if (mask.covers(star)) return false;
        if (masks.size()<2) return true;
        // Keep only outer masks so coincident edges cannot hide each other's exposed boundary.
        var outer=new ArrayList<Disc>();
        for (var mask:masks) {
            if (outer.stream().anyMatch(m->m.covers(mask))) continue;
            outer.removeIf(mask::covers);
            outer.add(mask);
        }
        if (freeArc(star,star,outer)) return true;
        // An uncovered hole can be wholly inside the stellar limb.
        for (var mask:outer) if (freeArc(mask,star,outer)) return true;
        return false;
    }

    private static boolean freeArc(Disc edge,Disc star,List<Disc> masks) {
        Vec x=Photometry.east(edge.centre),y=edge.centre.cross(x);
        var cuts=new ArrayList<Double>();
        cuts.add(0d);cuts.add(2*PI);
        if (edge!=star) intersections(edge,star,x,y,cuts);
        for (var mask:masks) if (mask!=edge) intersections(edge,mask,x,y,cuts);
        Collections.sort(cuts);
        // Coverage is constant on every open arc between two small-circle intersections.
        for (int i=1;i<cuts.size();i++) {
            if (cuts.get(i).equals(cuts.get(i-1))) continue;
            double a=(cuts.get(i)+cuts.get(i-1))/2;
            Vec point=edge.centre.mul(cos(edge.radius)).add(x.mul(sin(edge.radius)*cos(a))).add(y.mul(sin(edge.radius)*sin(a)));
            if (edge!=star && !star.covers(point)) continue;
            if (masks.stream().noneMatch(m->m!=edge && m.covers(point))) return true;
        }
        return false;
    }

    private static void intersections(Disc edge,Disc other,Vec x,Vec y,List<Double> cuts) {
        double d=angle(edge.centre,other.centre),r=edge.radius,s=other.radius;
        double nearest=abs(d-r),farthest=min(d+r,2*PI-d-r);
        if (d==0 || d==PI || s<nearest || s>farthest) return;
        // Half-angle form of the spherical cosine rule remains stable for tiny apparent disks.
        double h=sin((s+nearest)/2)*sin((s-nearest)/2)/(sin(d)*sin(r));
        double half=2*asin(sqrt(bound(h,0,1)));
        double mid=atan2(other.centre.dot(y),other.centre.dot(x));
        cuts.add((mid-half+2*PI)%(2*PI));cuts.add((mid+half+2*PI)%(2*PI));
    }
}
