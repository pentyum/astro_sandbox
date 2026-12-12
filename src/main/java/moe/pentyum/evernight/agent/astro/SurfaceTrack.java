package moe.pentyum.evernight.agent.astro;

import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;
import static moe.pentyum.evernight.agent.astro.ObservationWorld.Coordinates;

/** A central section through the start point and requested tangent; D(u cos θ + v sin θ) traces the ellipse. */
record SurfaceTrack(Ellipsoid shape,Vec u,Vec v) {
    static SurfaceTrack directed(Ellipsoid shape,Coordinates start,double bearing){
        double lon=toRadians(IEEEremainder(start.lon(),360)),lat=toRadians(start.lat()),az=toRadians(IEEEremainder(bearing,360));
        Vec n=polar(lon,lat),east=new Vec(-sin(lon),cos(lon),0);
        Vec tangent=east.mul(sin(az)).add(n.cross(east).mul(cos(az)));
        return new SurfaceTrack(shape,shape.stretch(n).unit(),shape.unscale(tangent).unit());
    }
    Coordinates site(double phase){
        Vec n=shape.unscale(u.mul(cos(phase)).add(v.mul(sin(phase)))).unit();
        return new Coordinates(n.lat(),IEEEremainder(n.lon(),360));
    }
    // Eight-point Gauss–Legendre quadrature in intervals no larger than a quarter turn.
    private static final double[] NODES={.1834346424956498,.525532409916329,.7966664774136267,.9602898564975363};
    private static final double[] WEIGHTS={.362683783378362,.3137066458778873,.2223810344533745,.1012285362903763};
    double arc(double phase){
        if(shape.spherical())return shape.aKm()*phase;
        int pieces=max(1,(int)ceil(phase/(PI/2)));
        double half=phase/(2*pieces),sum=0;
        Vec a=shape.stretch(u),b=shape.stretch(v);
        double aa=a.dot(a),bb=b.dot(b),ab=a.dot(b);
        for(int i=0;i<pieces;i++)for(int j=0;j<NODES.length;j++){
            double mid=(2*i+1)*half,delta=half*NODES[j];
            sum+=WEIGHTS[j]*(speed(mid-delta,aa,bb,ab)+speed(mid+delta,aa,bb,ab));
        }
        return sum*half;
    }
    private static double speed(double theta,double aa,double bb,double ab){
        double s=sin(theta),c=cos(theta);
        return sqrt(aa*s*s+bb*c*c-2*ab*s*c);
    }
    double phase(double distance){
        double rem=distance%arc(2*PI);
        if(rem==0)return 0;
        if(shape.spherical())return rem/shape.aKm();
        double lo=0,hi=2*PI;
        for(int i=0;i<52;i++){
            double mid=(lo+hi)/2;
            if(arc(mid)<rem)lo=mid;else hi=mid;
        }
        return (lo+hi)/2;
    }
}
