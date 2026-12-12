package moe.pentyum.evernight.agent.astro;

import java.util.List;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Photometry.ObjectAt;

/** Irradiance from one finite lamp, used for the terminator map and the resolved image. */
record SurfaceLight(ObjectAt source,double radius,double power,List<ObjectAt> masks){
    static SurfaceLight from(ObjectAt receiver,ObjectAt source,double radius,double power,List<ObjectAt> scene){
        var line=source.p().sub(receiver.p());
        double d=line.len(),r=receiver.boundRadius(),s=min(1,radius/d),c=sqrt(1-s*s);
        Vec aim=line.unit();
        // The cone to the lamp from anywhere on the receiving body lies within this envelope.
        var masks=scene.stream().filter(o->o.body()!=source.body() && o.body()!=receiver.body()
                && Occultation.candidate(o.p().sub(receiver.p()),aim,d+radius+r,s,c,o.boundRadius()+r)).toList();
        return new SurfaceLight(source,radius,power,masks);
    }

    // For distant secondary lights, a moon transiting its own planet can occult
    // essentially the same part of the planet as seen from every receiving pixel.
    // Compare differential parallax across the receiver to the lamp's angular radius.
    SurfaceLight distantReflection(ObjectAt receiver){
        if(masks.isEmpty())return this;
        double r=receiver.boundRadius();
        for(var mask:masks){
            double near=mask.p().sub(receiver.p()).len()-mask.boundRadius()-r;
            double separation=source.p().sub(mask.p()).len()+radius+mask.boundRadius();
            if(near<=0||r*separation>=1e-4*radius*near)return this;
        }
        double visible=Occultation.visible(receiver.p(),source.p(),radius,masks,source.body(),receiver.body(),null);
        return new SurfaceLight(source,radius,power*visible,List.of());
    }

    double irradiance(Vec point,Vec normal){
        Vec ray=source.p().sub(point);
        double d=ray.len(),mu=normal.dot(ray)/d,sinRadius=radius/d;
        if(mu<=-sinRadius)return 0;
        double flux=power/(d*d);
        if(mu>=sinRadius && masks.isEmpty())return flux*mu;
        var region=Occultation.region(point,source.p(),radius,masks,source.body(),null,new Occultation.Horizon(normal,0));
        if(region==Occultation.Uniform.FULL)return flux*max(0,mu);
        if(region==Occultation.Uniform.DARK)return 0;
        var clipped=(Occultation.Coverage)region;
        double[] cosine={0};
        clipped.integrate((offset,n,weight)->cosine[0]+=weight*max(0,normal.dot(ray.add(offset).unit())));
        return flux*cosine[0];
    }
}
