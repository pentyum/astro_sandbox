package moe.pentyum.evernight.agent.astro;

import java.util.random.RandomGenerator;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

/** Isotropic random centroid error in the tangent plane of the integrated source direction. */
final class AstrometricNoise {
    record Position(double az,double alt){}
    static Position sample(double az,double alt,double sigmaArcsec,RandomGenerator random){
        if(sigmaArcsec==0)return new Position(az,alt);
        double lon=az*RAD,lat=alt*RAD;
        Vec ray=polar(lon,lat),east=new Vec(-sin(lon),cos(lon),0),north=ray.cross(east);
        double sigma=sigmaArcsec*RAD/3600;
        Vec offset=east.mul(random.nextGaussian()*sigma).add(north.mul(random.nextGaussian()*sigma));
        Vec measured=ray.add(offset).unit();
        return new Position(measured.lon(),measured.lat());
    }
}
