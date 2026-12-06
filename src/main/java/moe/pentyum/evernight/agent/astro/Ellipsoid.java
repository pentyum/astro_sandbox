package moe.pentyum.evernight.agent.astro;

import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

/** Body-fixed semiaxes (km). Latitude and east longitude specify the outward reference-surface normal. */
record Ellipsoid(double aKm,double bKm,double cKm) {
    Ellipsoid {
        if(!(aKm>=bKm && bKm>=cKm && cKm>0 && Double.isFinite(aKm)))throw new IllegalArgumentException("无效的天体半轴");
    }
    static Ellipsoid sphere(double radius){return new Ellipsoid(radius,radius,radius);}
    static Ellipsoid oblate(double volumeRadius,double flattening){
        double a=volumeRadius/cbrt(1-flattening);
        return new Ellipsoid(a,a,a*(1-flattening));
    }
    boolean spherical(){return aKm==cKm;}
    double volumeRadius(){return spherical()?aKm:cbrt(aKm*bKm*cKm);}
    Ellipsoid scaled(double factor){return new Ellipsoid(aKm*factor,bKm*factor,cKm*factor);}
    Vec stretch(Vec q){return new Vec(aKm*q.x(),bKm*q.y(),cKm*q.z());}
    Vec unscale(Vec q){return new Vec(q.x()/aKm,q.y()/bKm,q.z()/cKm);}
    Vec position(Vec normal){return stretch(stretch(normal).unit());}
    Vec normal(Vec point){return unscale(unscale(point)).unit();}
}
