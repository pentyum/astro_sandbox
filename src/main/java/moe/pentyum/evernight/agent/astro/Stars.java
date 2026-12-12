package moe.pentyum.evernight.agent.astro;

import moe.pentyum.evernight.agent.astro.catalog.CatalogueRows;
import java.sql.*;
import java.io.IOException;
import java.nio.file.*;
import org.springframework.core.env.Environment;
import static moe.pentyum.evernight.agent.astro.SystemModel.State;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

@Service
final class Stars {
    static final double LIMIT=6, RANGE=10;
    final List<Star> all=new ArrayList<>(),hosts=new ArrayList<>();
    final Map<String,Star> keys=new HashMap<>();
    final Map<Integer,Star> byHip=new HashMap<>();
    final Dust dust;
    final StellarMotion motion;
    static final class Star {
        String key,spec,catalogName="",catalogueAliases="";
        StellarMotion.Track track;
        Map<String,Star> members=Map.of();
        int hip,index=-1;boolean host,sun,properKnown,combined,optical=true;double radial=Double.NaN;
        Vec u,p,v,proper;
        double d,epoch,g,bp,rp,colour,ag,abp,arp,a0,temp,radius,mass,lum;
        private volatile double oldColumn=Double.NaN;
        // Supplemental sources belong to a single exposure and have no slot in the shared arrays.
        private record ColumnDelta(Vec origin,double value){}
        private volatile ColumnDelta localDelta;
        double[] spectrum;
        double johnsonV=Double.NaN;
        Double radialVelocity(Eye observer,Vec sightline,Vec sourceVelocity){
            boolean sameSystem=observer.host==this||(track!=null && observer.host!=null && members.containsKey(observer.host.key));
            if(!sameSystem && !(track==null?Double.isFinite(radial):track.centre().knownRV()))return null;
            if(Double.isFinite(d))return sourceVelocity.sub(observer.v).dot(sightline);
            return radial-observer.v.dot(sightline);
        }
    }
    private static double n(ResultSet r,String col)throws SQLException{
        double v=r.getDouble(col);return r.wasNull()?Double.NaN:v;
    }
    static double or(double x,double fallback){return Double.isFinite(x)?x:fallback;}
    static Star readStar(ResultSet r)throws SQLException{
        Star s=new Star();s.key=r.getString("star_key");s.hip=r.getInt("hip_id");s.spec=r.getString("spec");
        double ra=n(r,"ra_deg")*RAD,dec=n(r,"dec_deg")*RAD,plx=n(r,"plx_mas");
        s.d=plx>0?1000/plx:Double.POSITIVE_INFINITY;
        s.u=gal(polar(ra,dec));s.p=Double.isFinite(s.d)?s.u.mul(s.d):ZERO;
        Vec east=gal(new Vec(-sin(ra),cos(ra),0)),north=gal(new Vec(-cos(ra)*sin(dec),-sin(ra)*sin(dec),cos(dec)));
        double pmra=n(r,"pmra"),pmdec=n(r,"pmdec");s.radial=n(r,"rv");
        s.properKnown=Double.isFinite(pmra)&&Double.isFinite(pmdec);
        s.proper=east.mul(or(pmra,0)).add(north.mul(or(pmdec,0))).mul(MAS/YEAR);
        s.v=s.u.mul(or(s.radial,0)).add(Double.isFinite(s.d)?s.proper.mul(s.d*PC_KM):ZERO);
        s.epoch=n(r,"epoch_jy");s.g=n(r,"g");s.bp=n(r,"bp");s.rp=n(r,"rp");s.johnsonV=n(r,"v_mag");
        s.a0=n(r,"a0");s.ag=n(r,"ag");s.abp=n(r,"abp");s.arp=n(r,"arp");
        s.colour=or(s.bp-s.rp-or(n(r,"reddening"),0),.82);
        s.temp=or(n(r,"teff"),Bands.estimatedT(s.colour));s.spectrum=Bands.spectrum(s.temp);
        double mG=s.g-5*log10(s.d/10)-or(s.ag,0);
        double R=Double.isFinite(mG)?sqrt(Bands.flux(mG-4.67)/s.spectrum[0]):1;
        s.radius=clamp(or(n(r,"radius_solar"),R),.005,1500);
        s.lum=pow(s.radius,2)*pow(s.temp/5772,4);
        s.mass=clamp(or(n(r,"mass_solar"),pow(s.lum,1/3.8)),.07,50);
        s.host=r.getBoolean("host_ok") && s.d<=RANGE && s.radius<3 && s.lum>.00005;
        return s;
    }
    Stars(JdbcTemplate jdbc,Dust dust,Environment env)throws IOException{
        this.dust=dust;
        jdbc.query("SELECT s.*,j.v_mag FROM observer_star s LEFT JOIN observer_johnson_v j USING(star_key) ORDER BY s.star_key",(RowCallbackHandler)r->add(readStar(r)));
        Star sol=new Star();sol.sun=true;sol.key="SUN";sol.spec="G2V";sol.p=ZERO;sol.u=X;sol.v=ZERO;sol.proper=ZERO;
        sol.d=0;sol.epoch=2016;sol.g=4.67;sol.bp=5.03;sol.rp=4.21;sol.johnsonV=Bands.SUN_V;sol.colour=.82;sol.radius=sol.mass=sol.lum=1;
        sol.temp=5772;sol.a0=sol.ag=sol.abp=sol.arp=0;sol.properKnown=true;sol.radial=0;sol.spectrum=Bands.spectrum(5772);add(sol);
        Path dir=Path.of(env.getProperty("ASTRO_REFERENCE","/mnt/data/yaoyao/astro-catalog-import/observer-reference"));
        for(var row:CatalogueRows.tsv(Files.newBufferedReader(dir.resolve("confirmed_planets.tsv")))){
            var star=keys.get(row.get("star_key"));
            if(star!=null)star.catalogName=row.get("hostname");
        }
        motion=new StellarMotion(this,CatalogueRows.tsv(Files.newBufferedReader(dir.resolve("confirmed_companions.tsv"))));
        motion.aliases.forEach((alias,key)->{
            var source=keys.get(key);
            source.catalogueAliases+="|"+alias+"|Gaia DR3 "+alias;
            var duplicate=keys.remove(alias);
            if(duplicate!=null){
                all.remove(duplicate);hosts.remove(duplicate);
                if(duplicate.hip>0){byHip.put(duplicate.hip,source);source.catalogueAliases+="|HIP "+duplicate.hip;}
            }
        });
        for(int i=0;i<all.size();i++)all.get(i).index=i;
        var groups=new IdentityHashMap<StellarMotion.Centre,Map<String,Star>>();
        for(var star:all)if(star.track!=null){
            star.members=groups.computeIfAbsent(star.track.centre(),k->new HashMap<>());
            star.members.put(star.key,star);
        }
        if(all.size()<180000||hosts.isEmpty())throw new IllegalStateException("Observer catalogue unavailable");
    }
    Star supplement(String key,Map<String,String> row,Star host){
        Star s=new Star();s.key=key;s.epoch=host.epoch;s.u=host.u;s.d=host.d;s.p=host.p;s.v=host.v;s.proper=host.proper;
        s.optical=!row.get("g_mag").isBlank();s.g=CatalogueRows.num(row,"g_mag",99);s.bp=CatalogueRows.num(row,"bp_mag",Double.NaN);s.rp=CatalogueRows.num(row,"rp_mag",Double.NaN);
        s.ag=s.abp=s.arp=s.a0=Double.NaN;s.colour=or(s.bp-s.rp,.82);s.temp=Bands.estimatedT(s.colour);s.spectrum=Bands.spectrum(s.temp);
        double absolute=s.g-5*log10(s.d/10);s.radius=sqrt(Bands.flux(absolute-4.67)/s.spectrum[0]);
        s.lum=s.radius*s.radius*pow(s.temp/5772,4);s.mass=pow(s.lum,1/3.8);s.properKnown=host.properKnown;
        if(!s.optical){s.mass=.07;s.radius=.1;s.lum=0;s.temp=1000;s.spectrum=Bands.spectrum(s.temp);}
        add(s);return s;
    }
    private void add(Star s){s.index=all.size();all.add(s);keys.put(s.key,s);if(s.hip>0)byHip.put(s.hip,s);if(s.host)hosts.add(s);}
    record Eye(Vec p,Vec v,Vec dustOrigin,Star host){
        Eye(Vec p,Vec v,Vec dustOrigin){this(p,v,dustOrigin,null);}
    }
    record Light(Star source,Vec dir,double g,Double bp,Double rp,Double johnsonV,double diameter,Double radialVelocity,double rangeKm){}
    // Orbit phases and catalogue positions refer to light received at the reference observer.
    // A simultaneous position is evaluated one reference light travel time later on that clock.
    static State physical(Star s,double t){
        if(s.track!=null)return s.track.at(t+s.track.centre().lightSeconds());
        return new State(s.p.mul(PC_KM).add(s.v.mul(t+(2000-s.epoch)*YEAR+s.d*PC_KM/C)),s.v);
    }
    record Emission(Vec offsetPc,Vec velocity){}
    static Emission emission(Star s,Eye eye,double t){
        if(s.track==null){
            Vec simultaneous=s.p.sub(eye.p).add(s.v.mul((t+(2000-s.epoch)*YEAR)/PC_KM+s.d/C));
            // Positive root of |r - v dt| = c dt, expressed in pc/c.
            Vec beta=s.v.mul(1/C);double dot=simultaneous.dot(beta);
            double delay=simultaneous.dot(simultaneous)/(max(1e-300,sqrt(dot*dot+(1-beta.dot(beta))*simultaneous.dot(simultaneous))+dot));
            return new Emission(simultaneous.sub(beta.mul(delay)),s.v);
        }
        double phase=t;
        State state=s.track.at(phase);
        for(int i=0;i<6;i++){
            Vec offset=state.p().mul(1/PC_KM).sub(eye.p);
            double next=t+s.track.centre().lightSeconds()-offset.len()*PC_KM/C;
            if(abs(next-phase)<1e-5)return new Emission(offset,state.v());
            phase=next;state=s.track.at(phase);
        }
        return new Emission(state.p().mul(1/PC_KM).sub(eye.p),state.v());
    }
    TargetAstrometry astrometry(Star s,Eye eye,double t){
        if(!Double.isFinite(s.d)){
            Vec ray=s.u.add(s.proper.mul(t+(2000-s.epoch)*YEAR)),u=ray.unit();
            return TargetAstrometry.project(u,null,s.radialVelocity(eye,u,s.v),
                    s.properKnown?s.proper.mul(1/ray.len()):null,null,"M").withCatalogueVelocity(s);
        }
        var emitted=emission(s,eye,t);
        Vec ray=emitted.offsetPc,u=ray.unit(),relative=emitted.velocity.sub(eye.v);
        double dist=ray.len();
        double ag=Double.isFinite(s.ag)?s.ag:Bands.extinction(0,s.colour,
                Double.isFinite(s.a0)?s.a0:dust.column(ZERO,s.p));
        double absolute=(s.sun?s.g:s.g-5*log10(s.d/10)-ag)+TargetAstrometry.G_AB_OFFSET;
        return TargetAstrometry.project(u,dist,dist>0?s.radialVelocity(eye,u,emitted.velocity):null,
                dist>0&&(s.properKnown||s.track!=null)?relative.mul(1/(dist*PC_KM)):null,absolute,"M").withCatalogueVelocity(s);
    }
    private static final java.lang.invoke.VarHandle COLUMN =
            java.lang.invoke.MethodHandles.arrayElementVarHandle(double[].class);
    private final Map<Vec,double[]> caches=new LinkedHashMap<>(12,.75f,true){
        protected boolean removeEldestEntry(Map.Entry<Vec,double[]> entry){return size()>8;}
    };
    private double[] cache(Vec origin){
        if(origin.len()<1e-10)return null;
        synchronized(caches){
            return caches.computeIfAbsent(origin,k->{
                double[] values=new double[all.size()];
                Arrays.fill(values,Double.NaN);
                return values;
            });
        }
    }
    private static Vec dustTarget(Star s){
        return Double.isFinite(s.d)?s.p:s.u.mul(2000);
    }
    private double referenceColumn(Star s){
        double value=s.oldColumn;
        if(Double.isFinite(value))return value;
        synchronized(s){
            if(!Double.isFinite(s.oldColumn))s.oldColumn=dust.column(ZERO,dustTarget(s));
            return s.oldColumn;
        }
    }
    private double extinctionDelta(Star s,Vec origin,double[] cached){
        if(cached==null)return 0;
        if(s.index<0){
            var local=s.localDelta;
            if(local==null||!local.origin.equals(origin)){
                local=new Star.ColumnDelta(origin,dust.column(origin,dustTarget(s))-referenceColumn(s));
                s.localDelta=local;
            }
            return local.value;
        }
        double delta=(double)COLUMN.getAcquire(cached,s.index);
        if(Double.isFinite(delta))return delta;
        // Concurrent misses compute the same value, without serializing whole sky scans.
        delta=dust.column(origin,dustTarget(s))-referenceColumn(s);
        COLUMN.setRelease(cached,s.index,delta);
        return delta;
    }
    // Preselect once before a long image integration. Inertial field tracking removes the
    // site rotation. A 1 degree guard covers aberration below 0.005 c (less than 0.29 deg)
    // and parallax over 1e-5 pc at 0.1 pc. Keep binaries, close neighbours and fast movers.
    record TrackedField(Vec origin,List<Star> selected,List<Star> all){
        List<Star> at(Eye eye){
            return eye.p.sub(origin).len()<=1e-5 && eye.v.len()<=.005*C?selected:all;
        }
    }

    static TrackedField tracked(List<Star> sources,Eye start,Vec aim,double width,double t,double seconds){
        double edge=cos(atan(sqrt(2)*tan(width*RAD/2))+RAD);
        var selected=new ArrayList<Star>();
        for(Star s:sources){
            if(s.track==null){
                Vec ray;
                if(Double.isFinite(s.d)){
                    ray=emission(s,start,t).offsetPc();
                    if(ray.len()>=.1 && s.v.len()<.1*C && ray.dot(aim)<edge*ray.len())continue;
                }else{
                    ray=s.u.add(s.proper.mul(t+(2000-s.epoch)*YEAR));
                    if(s.proper.len()*seconds<.001 && ray.dot(aim)<edge*ray.len())continue;
                }
            }
            selected.add(s);
        }
        return new TrackedField(start.p,selected,sources);
    }

    interface Filter {boolean accept(Vec apparent);}
    List<Light> observe(Eye eye,double t,double limit,Filter field,Set<String> exclude){
        return observe(all,eye,t,limit,field,exclude);
    }
    List<Light> observe(Iterable<Star> candidates,Eye eye,double t,double limit,Filter field,Set<String> exclude){
        return observe(candidates,eye,t,limit,field,exclude,null);
    }
    List<Light> observe(Iterable<Star> candidates,Eye eye,double t,double limit,Filter field,Set<String> exclude,Occultation.Horizon horizon){
        List<Light> found=new ArrayList<>();double[] cached=cache(eye.dustOrigin);
        for(Star s:candidates){
            if(!s.optical||exclude.contains(s.key))continue;
            double dt=t+(2000-s.epoch)*YEAR;
            Vec ray,velocity=s.v;double dist,distMag;
            if(Double.isFinite(s.d)){
                var emitted=emission(s,eye,t);ray=emitted.offsetPc;velocity=emitted.velocity;
                dist=ray.len();if(dist<=s.radius*RS/PC_KM)continue;
                distMag=5*log10(dist/(s.sun?10:s.d));ray=ray.mul(1/dist);
            }else{ray=s.u.add(s.proper.mul(dt)).unit();dist=Double.POSITIVE_INFINITY;distMag=0;}
            Vec apparent=aberrate(ray,eye.v);if(!field.accept(apparent))continue;
            boolean below=horizon!=null && horizon.normal().dot(ray)+horizon.offset()<=0;
            if(below && Double.isFinite(dist) && horizon.height(ray)<=-asin(clamp(s.radius*RS/(dist*PC_KM),0,1)))continue;
            // Original measured extinction caps the possible brightening when available.
            if(Double.isFinite(s.ag)&&s.g+distMag-s.ag>limit+.05)continue;
            double diff=extinctionDelta(s,eye.dustOrigin,cached);
            // A missing distance uses absolute extinction to estimate angular size, even at the Sun.
            double old=Double.isFinite(s.a0)?s.a0:
                    cached==null && Double.isFinite(s.d)?0:referenceColumn(s);
            double now=max(0,old+diff);
            double ds=velocity.dot(ray)-s.v.dot(s.u),dv=eye.v.dot(ray);
            double g=s.g+distMag+correction(s,0,old,now,ds,dv);
            if(g>limit)continue;
            Double bp=Double.isFinite(s.bp)?s.bp+distMag+correction(s,1,old,now,ds,dv):null;
            Double rp=Double.isFinite(s.rp)?s.rp+distMag+correction(s,2,old,now,ds,dv):null;
            Double vMag=null;
            if(Double.isFinite(s.johnsonV)){
                double extinction=Bands.vExtinction(s.spectrum,now)-Bands.vExtinction(s.spectrum,old);
                vMag=s.johnsonV+distMag+extinction+velocityCorrection(s,3,ds,dv);
            }
            double angularRadius=Double.isFinite(dist)?s.radius*RS/(dist*PC_KM):
                RS/(10*PC_KM)*sqrt(Bands.flux(g-Bands.extinction(0,s.colour,now)-4.67)/s.spectrum[0]);
            if(below && !Double.isFinite(dist) && horizon.height(ray)<=-asin(clamp(angularRadius,0,1)))continue;
            found.add(new Light(s,apparent,g,bp,rp,vMag,2*toDegrees(asin(clamp(angularRadius,0,1)))*3600,
                    s.radialVelocity(eye,ray,velocity),dist*PC_KM));
        }return found;
    }
    private static double correction(Star s,int band,double old,double now,double ds,double dv){
        double measured=switch(band){case 0->s.ag;case 1->s.abp;default->s.arp;};
        double ext=old>.02&&Double.isFinite(measured)?(now-old)*measured/old:
            Bands.extinction(band,s.colour,now)-Bands.extinction(band,s.colour,old);
        return ext+velocityCorrection(s,band,ds,dv);
    }
    private static double velocityCorrection(Star s,int band,double ds,double dv){
        double k=s.spectrum[Bands.COUNT+band];return 2.5/log(10)*(k*ds-(k-2)*dv)/C;
    }
}
