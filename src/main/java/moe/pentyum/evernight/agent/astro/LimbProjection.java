package moe.pentyum.evernight.agent.astro;

import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Photometry.ObjectAt;
import static moe.pentyum.evernight.agent.astro.SystemModel.Axes;

/** Perspective rays through an image plane. Coordinates in a source frame cover its exact limb on the unit disk. */
record LimbProjection(Vec centre,Vec x,Vec y) {
    Vec ray(double u,double v){return centre.add(x.mul(u)).add(y.mul(v));}

    record Figure(Vec offset,Ellipsoid shape,Axes axes){
        static Figure of(Vec eye,ObjectAt o){
            return new Figure(o.p().sub(eye),o.body().surface(),o.axes());
        }
        Vec local(Vec v){return axes==null?v:new Vec(v.dot(axes.x()),v.dot(axes.y()),v.dot(axes.z()));}
        Vec inertial(Vec v){return axes==null?v:axes.apply(v);}
        Vec scaled(Vec v){return shape.unscale(local(v));}

        LimbProjection frame(){
            Vec w=offset.unit();
            // For an extremely close, oblique observer, use a separating image plane.
            if(offset.dot(w)<=shape.stretch(local(w)).len())
                w=inertial(shape.unscale(scaled(offset))).unit();
            Vec east=Photometry.east(w),north=w.cross(east);
            double d=w.dot(offset);
            Vec axis=offset.mul(1/d),z=shape.stretch(local(w));
            Vec ex=shape.stretch(local(east.sub(w.mul(east.dot(axis)))));
            Vec ey=shape.stretch(local(north.sub(w.mul(north.dot(axis)))));
            // Dual of the ellipsoid's tangent cone, expressed relative to the projected centre.
            double den=(d-z.len())*(d+z.len());
            double mx=-ex.dot(z)/den,my=-ey.dot(z)/den;
            double xx=ex.dot(ex)/den+mx*mx,xy=ex.dot(ey)/den+mx*my,yy=ey.dot(ey)/den+my*my;
            double a=sqrt(xx),b=xy/a,c=sqrt(yy-b*b);
            return new LimbProjection(axis.add(east.mul(mx)).add(north.mul(my)),east.mul(a).add(north.mul(b)),north.mul(c));
        }
        Hit project(LimbProjection frame){
            Vec q=scaled(offset);
            double k=(q.len()-1)*(q.len()+1);
            if(k<=0)return null;
            Vec o=scaled(frame.centre).mul(1/k),a=scaled(frame.x).mul(1/k),b=scaled(frame.y).mul(1/k);
            Vec oz=q.cross(o),az=q.cross(a),bz=q.cross(b);
            // |v|² - |q × v|² is the half-discriminant of the ray/ellipsoid quadratic.
            // This form avoids subtracting two squared astronomical distances for a tiny disk.
            return new Hit(Conic.gram(o,a,b).minus(Conic.gram(oz,az,bz)),q.dot(o),q.dot(a),q.dot(b));
        }
        boolean blocksPoint(Vec ray){
            Vec q=scaled(offset),v=scaled(ray);
            double k=(q.len()-1)*(q.len()+1),b=q.dot(v);
            if(k<=0||b<=0)return false;
            Vec cross=q.cross(v);
            double disc=v.dot(v)-cross.dot(cross);
            return disc>=0 && b+sqrt(disc)>k; // near intersection is before the target at parameter one
        }
        Vec normal(Vec relativeSurfacePoint){
            return inertial(shape.unscale(scaled(relativeSurfacePoint))).unit();
        }
    }

    /** The reciprocal distance parameter of the near intersection; zero denotes a forward-ray miss. */
    record Hit(Conic limb,double base,double dx,double dy){
        double front(double x,double y){
            double b=base+dx*x+dy*y,v=limb.at(x,y);
            return b>0 && v>=0?b+sqrt(v):0;
        }
    }
}
