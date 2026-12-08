package moe.pentyum.evernight.agent.astro;

import java.util.*;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

final class SystemModel {
    static final double GM_EARTH=398600.435507, SOLAR_MASS=332946.0487, DAY=86400;
    record Orbit(double aKm,double e,double inc,double node,double peri,double mean,double periodDays,String plane){}
    record Spin(double days,double tilt,double node,double phase,double precessionYears,Double poleRa,Double poleDec,Double raRate,Double decRate){
        Spin {if(raRate==null)raRate=0d;if(decRate==null)decRate=0d;}
        Spin(double d,double tilt,double node,double phase,double pre,Double ra,Double dec){this(d,tilt,node,phase,pre,ra,dec,0d,0d);}
    }
    record Body(String key,String name,String kind,String parent,String origin,String note,
                double massEarth,double radiusKm,double tempK,double absG,double absBP,double absRP,double luminosity,
                double albedo,double bond,double greenhouse,String colour,Orbit orbit,Spin spin,Double absV,Ellipsoid shape,String starKey){
        Body {
            if(!"star".equals(kind))Objects.requireNonNull(shape,"行星和卫星缺少参考面");
        }
        Body(String key,String name,String kind,String parent,String origin,String note,double massEarth,double radiusKm,
             double tempK,double absG,double absBP,double absRP,double luminosity,double albedo,double bond,
             double greenhouse,String colour,Orbit orbit,Spin spin){
            this(key,name,kind,parent,origin,note,massEarth,radiusKm,tempK,absG,absBP,absRP,luminosity,albedo,bond,
                    greenhouse,colour,orbit,spin,null,"star".equals(kind)?null:Ellipsoid.sphere(radiusKm),null);
        }
        Ellipsoid surface(){return shape==null?Ellipsoid.sphere(radiusKm):shape;}
        Body withShape(Ellipsoid axes){
            return new Body(key,name,kind,parent,origin,note,massEarth,radiusKm,tempK,absG,absBP,absRP,luminosity,
                    albedo,bond,greenhouse,colour,orbit,spin,absV,axes,starKey);
        }
        double escapeKms(){return sqrt(2*GM_EARTH*massEarth/(shape==null?radiusKm:shape.volumeRadius()));}
        boolean star(){return kind.equals("star");}
        boolean real(){return origin.equals("catalogue");}
    }
    record World(long salt,String hostKey,String title,String stationKey,boolean solar,List<String> backgroundExclusions,List<Body> bodies){
        Body body(String key){return bodies.stream().filter(b->b.key.equals(key)).findFirst().orElseThrow();}
        boolean isEarth(String key){return solar && "earth".equals(key);}
        Body station(){return body(stationKey);}
    }
    record State(Vec p,Vec v){
        static final State ZERO_STATE=new State(ZERO,ZERO);
        State scaled(double k){return new State(p.mul(k),v.mul(k));}
        State add(State s){return new State(p.add(s.p),v.add(s.v));}
    }
    record Axes(Vec x,Vec y,Vec z){
        Vec apply(Vec q){return x.mul(q.x()).add(y.mul(q.y())).add(z.mul(q.z()));}
    }
    static final Axes ECLIPTIC=new Axes(gal(X),gal(Y.rx(23.43929111*RAD)),gal(Z.rx(23.43929111*RAD)));
    static Axes skyPlane(Vec u){
        Vec east=gal(Z).cross(u).unit(),north=u.cross(east).unit();
        return new Axes(north,east,u.mul(-1));
    }
    static State orbit(Orbit o,double t,Axes frame){
        double M=IEEEremainder(o.mean*RAD+2*PI*IEEEremainder(t,o.periodDays*DAY)/(o.periodDays*DAY),2*PI);
        double E=o.e<.8?M:copySign(PI,M);
        for(int j=0;j<24;j++){double step=(E-o.e*sin(E)-M)/(1-o.e*cos(E));E-=step;if(abs(step)<1e-14)break;}
        double k=sqrt(1-o.e*o.e),w=2*PI/(o.periodDays*DAY)/(1-o.e*cos(E));
        Vec p=new Vec(o.aKm*(cos(E)-o.e),o.aKm*k*sin(E),0),v=new Vec(-o.aKm*sin(E)*w,o.aKm*k*cos(E)*w,0);
        return new State(orient(p,o,frame),orient(v,o,frame));
    }
    static Vec orient(Vec p,Orbit o,Axes frame){return frame.apply(p.rz(o.peri*RAD).rx(o.inc*RAD).rz(o.node*RAD));}
    static Axes frame(Orbit o,Stars.Star host){return "visual".equals(o.plane)?StellarMotion.visual(host.u):"sky".equals(o.plane)?skyPlane(host.u):ECLIPTIC;}
    static Map<String,State> states(World world,Stars.Star host,double time){
        Map<String,State> map=new LinkedHashMap<>();map.put("bary",State.ZERO_STATE);
        State primary=host!=null&&host.track!=null?Stars.physical(host,time):null;
        for(Body b:world.bodies){
            if(primary!=null && b.starKey!=null && host.members.containsKey(b.starKey)){
                State member=Stars.physical(host.members.get(b.starKey),time);
                map.put(b.key,member.add(primary.scaled(-1)));
                continue;
            }
            State rel=b.orbit==null?State.ZERO_STATE:orbit(b.orbit,time,frame(b.orbit,host));
            map.put(b.key,map.getOrDefault(b.parent,State.ZERO_STATE).add(rel));
        }
        // Satellite elements describe positions relative to their planet. Place the planet/moon pair around its guiding orbit.
        for(Body p:world.bodies){if(world.solar||!"planet".equals(p.kind))continue;
            State parent=map.get(p.key);Vec dp=ZERO,dv=ZERO;double mass=p.massEarth;
            for(Body m:world.bodies)if(p.key.equals(m.parent)){State ms=map.get(m.key);mass+=m.massEarth;
                dp=dp.add(ms.p.sub(parent.p).mul(m.massEarth));dv=dv.add(ms.v.sub(parent.v).mul(m.massEarth));}
            State offset=new State(dp.mul(-1/mass),dv.mul(-1/mass));
            map.put(p.key,parent.add(offset));for(Body m:world.bodies)if(p.key.equals(m.parent))map.put(m.key,map.get(m.key).add(offset));
        }
        Vec pc=ZERO,vc=ZERO;double total=0;
        for(Body b:world.bodies){State q=map.get(b.key);pc=pc.add(q.p.mul(b.massEarth));vc=vc.add(q.v.mul(b.massEarth));total+=b.massEarth;}
        State back=new State(pc.mul(-1/total),vc.mul(-1/total));map.replaceAll((k,q)->q.add(back));return map;
    }
    record Site(State state,Vec east,Vec north,Vec up){}
    record PoleFrame(Vec axis,Vec base,Vec frameVelocity){}
    static PoleFrame poleFrame(Body b,double t,Stars.Star host){
        Spin s=b.spin;
        double pre=s.precessionYears==0?0:2*PI/(s.precessionYears*YEAR);
        if(s.poleRa!=null&&s.poleDec!=null){
            double ra=(s.poleRa+s.raRate*t/(100*YEAR))*RAD,dec=(s.poleDec+s.decRate*t/(100*YEAR))*RAD;
            Vec axis=gal(polar(ra,dec)),base=gal(new Vec(-sin(ra),cos(ra),0));
            Vec drift=gal(Z).mul(s.raRate*RAD/(100*YEAR)).sub(base.mul(s.decRate*RAD/(100*YEAR)));
            double twist=IEEEremainder(t*pre,2*PI);
            return new PoleFrame(axis.rotate(ECLIPTIC.z,twist),base.rotate(ECLIPTIC.z,twist),
                ECLIPTIC.z.mul(pre).add(drift.rotate(ECLIPTIC.z,twist)));
        }
        Axes ref=b.orbit==null?ECLIPTIC:frame(b.orbit,host);
        double inc=b.orbit==null?0:b.orbit.inc*RAD,node=b.orbit==null?0:b.orbit.node*RAD;
        double twist=s.node*RAD+IEEEremainder(t*pre,2*PI);
        Vec axis=ref.apply(Z.rx(s.tilt*RAD).rz(twist).rx(inc).rz(node));
        Vec base=ref.apply(X.rz(twist).rx(inc).rz(node));
        return new PoleFrame(axis,base,ref.apply(Z.rx(inc).rz(node)).mul(pre));
    }
    static Axes bodyAxes(Body b,double t,PoleFrame pole){
        Spin s=b.spin;Vec axis=pole.axis,base=pole.base;
        double w=s.phase*RAD+2*PI*IEEEremainder(t,s.days*DAY)/(s.days*DAY);
        Vec prime=base.mul(cos(w)).add(axis.cross(base).mul(sin(w)));
        return new Axes(prime,axis.cross(prime),axis);
    }
    static Site site(Body b,State center,double t,double lat,double lon,Stars.Star host){
        PoleFrame pole=poleFrame(b,t,host);
        var axes=bodyAxes(b,t,pole);
        Vec n=polar(lon*RAD,lat*RAD),up=axes.apply(n).unit();
        Vec east=axes.apply(new Vec(-sin(lon*RAD),cos(lon*RAD),0)).unit(),north=up.cross(east).unit();
        Vec r=axes.apply(b.surface().position(n)),omega=pole.axis.mul(2*PI/(b.spin.days*DAY)).add(pole.frameVelocity);
        return new Site(center.add(new State(r,omega.cross(r))),east,north,up);
    }
    static double period(double a,double mass){return 2*PI*sqrt(a*a*a/(GM_EARTH*mass))/DAY;}
    static double temp(double fluxInEarthUnits,double bond,double greenhouse){
        return 278.3299*pow(max(0,fluxInEarthUnits*(1-bond)),.25)+greenhouse;
    }

    // Freeze a solid body's reference temperature at epoch zero. Short shadows do not cool its exobase.
    static Map<String,Double> referenceTemperatures(World world,Stars.Star host){
        var positions=states(world,host,0);
        var stars=world.bodies.stream().filter(Body::star).toList();
        var temperatures=new LinkedHashMap<String,Double>();
        for(var body:world.bodies){
            if(body.star())continue;
            double flux=0;
            for(var star:stars){
                double distance=positions.get(star.key).p.sub(positions.get(body.key).p).len();
                flux+=star.luminosity*pow(AU_KM/distance,2);
            }
            double temperature=temp(flux,body.bond,body.greenhouse);
            if(!Double.isFinite(temperature))throw WorldFactory.bad("开局星体间距无法计算参考表温");
            temperatures.put(body.key,temperature);
        }
        return Map.copyOf(temperatures);
    }
}
