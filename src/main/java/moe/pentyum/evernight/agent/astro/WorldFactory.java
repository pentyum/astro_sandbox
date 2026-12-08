package moe.pentyum.evernight.agent.astro;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

@Service
final class WorldFactory {
    record Options(String area,String target,Boolean realOnly,Integer planets,Integer moons,String binary,String host,Boolean allowStationMove,Boolean timeForwardOnly,
                   WorldStore.Movement movementMode,Boolean revealStartCoordinates,Boolean allowDaylightObservation,
                   Boolean photometricNoise,Double fluxNoisePercent,Population.LandingId landing,Boolean allowWebSearch,Boolean revealLandingScope, String gameMode,Boolean astrometricNoise,Double astrometrySigmaArcsec,ObservatoryBusiness.Config management,Boolean seeingEnabled,Double seeingCorrelationDeg,Double seeingMedianArcsec,Double seeingLogScatter,Double seeingEscapeKms){
        Options(String area,String target,Boolean realOnly,Integer planets,Integer moons,String binary,String host,Boolean allowStationMove,Boolean timeForwardOnly){
            this(area,target,realOnly,planets,moons,binary,host,allowStationMove,timeForwardOnly,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null);
        }
    }
    private final Stars stars;
    private final TargetIndex targets;
    private final Map<String,List<Map<String,String>>> confirmed=new HashMap<>();
    private final List<Map<String,String>> solar;
    private final Map<String,Ellipsoid> solarShapes=new HashMap<>();
    private final Map<String,List<Map<String,String>>> companions;
    private final Map<String,String> aliases=new HashMap<>();
    private final List<Stars.Star> pool;
    private final java.security.SecureRandom random=new java.security.SecureRandom();
    WorldFactory(Stars stars,TargetIndex targets,Environment env)throws IOException{
        this.stars=stars;this.targets=targets;
        Path dir=Path.of(env.getProperty("ASTRO_REFERENCE","/mnt/data/yaoyao/astro-catalog-import/observer-reference"));
        for(Map<String,String> p:tsv(Files.newBufferedReader(dir.resolve("confirmed_planets.tsv"))))
            confirmed.computeIfAbsent(p.get("star_key"),k->new ArrayList<>()).add(p);
        solar=tsv(new InputStreamReader(Objects.requireNonNull(getClass().getResourceAsStream("/solar-bodies.tsv"))));
        for(var row:solar)solarShapes.put(row.get("key"),new Ellipsoid(
                Double.parseDouble(row.get("axis_a_km")),Double.parseDouble(row.get("axis_b_km")),Double.parseDouble(row.get("axis_c_km"))));
        companions=stars.motion.companions;
        for(var group:companions.values())for(var row:group){
            String host=row.get("host_key"),other=row.get("companion_key");
            if(!row.getOrDefault("suppress_alias_key","").isBlank())aliases.put(row.get("suppress_alias_key"),host);
            if(other!=null&&!other.isBlank()&&!other.equals(host)){
                if(!confirmed.containsKey(other)||confirmed.get(host).get(0).get("hostname").compareTo(confirmed.get(other).get(0).get("hostname"))<0)aliases.put(other,host);
            }
        }
        aliases.put("2947050466531873024","CNS5:1676");
        aliases.put("1872046574983497216","1872046609345556480");
        pool=stars.all.stream().filter(s->!s.sun&&!aliases.containsKey(s.key)&&s.d<=Stars.RANGE&&(s.host||confirmed.containsKey(s.key))).toList();
    }
    static List<Map<String,String>> tsv(Reader input)throws IOException{
        try(var r=new BufferedReader(input)){
            String[] header=r.readLine().strip().split("\t");List<Map<String,String>> out=new ArrayList<>();
            for(String line;(line=r.readLine())!=null;){
                if(line.isBlank()||line.startsWith("#"))continue;
                String[] vals=line.split("\t",-1);Map<String,String> row=new HashMap<>();
                for(int j=0;j<header.length;j++) row.put(header[j],j<vals.length?vals[j]:"");out.add(row);
            }return out;
        }
    }
    static double num(Map<String,String> m,String k,double fallback){
        String v=m.get(k);if(v==null||v.isBlank())return fallback;
        try{double d=Double.parseDouble(v);return Double.isFinite(d)?d:fallback;}catch(NumberFormatException ex){return fallback;}
    }
    static String valid(String v,String fallback,String... choices){
        String value=v==null?fallback:v;if(!List.of(choices).contains(value))throw bad("无效筛选项");return value;
    }
    static ResponseStatusException bad(String msg){return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,msg);}
    static int count(Integer v,int def,int lo,int hi){int n=v==null?def:v;if(n<lo||n>hi)throw bad("天体数量超出范围");return n;}
    List<Stars.Star> catalogueHosts(){
        List<Stars.Star> all=new ArrayList<>();all.add(stars.keys.get("SUN"));all.addAll(pool);return all;
    }
    World build(Stars.Star s,Population.Rules rules,long seed){
        boolean measured=s.sun||confirmed.containsKey(s.key);
        Random r=new Random(measured?s.key.hashCode()*6364136223846793005L:seed);
        int np=rules.minPlanets()+r.nextInt(rules.maxPlanets()-rules.minPlanets()+1);
        int nm=rules.maxMoons();
        List<Body> bodies=new ArrayList<>();List<String> excludes=new ArrayList<>(List.of(s.key));
        String hostName=systemName(s);
        Body primary=catalogueBody("primary",s);
        bodies.add(primary);
        if(s.sun) addSolar(bodies);
        else{
            var binary=stars.motion.measured.get(s.key);
            if(binary!=null&&!companions.containsKey(s.key)){
                primary=addBinary(binary,s,bodies,excludes);
                hostName=binary.name();
            }
            if(confirmed.containsKey(s.key)){
                Map<String,Body> partners=addKnownCompanions(s,bodies,excludes);
                addConfirmed(s,primary,bodies,r);
                for(var entry:partners.entrySet())if(confirmed.containsKey(entry.getKey()))
                    addConfirmed(stars.keys.get(entry.getKey()),entry.getValue(),bodies,r);
            }
            else generate(bodies,r,np,nm,binary,rules);
        }
        String first=bodies.stream().filter(b->!b.star()).findFirst().orElseThrow().key();
        return withShapes(new World(seed,s.key,hostName,first,s.sun,List.copyOf(excludes),List.copyOf(bodies)));
    }
    World withShapes(World world){
        if(world.bodies().stream().allMatch(b->b.star()||b.shape()!=null))return world;
        var bodies=new ArrayList<Body>();
        for(Body b:world.bodies()){
            if(!b.star() && b.shape()==null){
                var axes=world.solar()?solarShapes.get(b.key()):null;
                if(axes==null && "generated".equals(b.origin())){
                    // A cloned historical room has a different salt from its catalogue. Its seeded orbit and mass
                    // identify the original body; rounding also survives MySQL JSON number round-trips.
                    long seed=31L*world.hostKey().hashCode()+b.key().hashCode();
                    seed=seed*0x9e3779b97f4a7c15L+round(b.massEarth()*1e8);
                    var draw=new SplittableRandom(seed ^ round(b.orbit().aKm()*100));
                    double u=draw.nextDouble();
                    axes=Ellipsoid.oblate(b.radiusKm(),("moon".equals(b.kind())?.02:.03)*u*u);
                }
                b=b.withShape(axes==null?Ellipsoid.sphere(b.radiusKm()):axes);
            }
            bodies.add(b);
        }
        return new World(world.salt(),world.hostKey(),world.title(),world.stationKey(),world.solar(),world.backgroundExclusions(),List.copyOf(bodies));
    }
    private String systemName(Stars.Star s){
        if(s.sun)return "太阳系";
        if(confirmed.containsKey(s.key))return confirmed.get(s.key).get(0).get("hostname");
        return s.hip>0?"HIP "+s.hip:"Gaia DR3 "+s.key;
    }
    // Restore the catalogue primary at the barycentre when importing an old simulated binary into a new game.
    World forNewGame(World world){
        if(world.bodies().stream().noneMatch(b->b.key().equals("secondary")&&b.star()&&b.origin().equals("generated")))return world;
        var host=Objects.requireNonNull(stars.keys.get(world.hostKey()));
        if(stars.motion.measured.containsKey(host.key))return world; // A measured binary can lack a separate photometry row.
        String name=systemName(host);
        var bodies=new ArrayList<Body>();
        bodies.add(catalogueBody("primary",host));
        for(var body:world.bodies())if(!body.key().equals("primary")&&!body.key().equals("secondary"))bodies.add(body);
        return new World(world.salt(),host.key,name,world.stationKey(),world.solar(),world.backgroundExclusions(),List.copyOf(bodies));
    }
    // Worlds store the planet population and stable local keys. Stellar data come from the shared catalogue.
    World withStellarData(World w){
        var host=stars.keys.get(w.hostKey());
        var bodies=new ArrayList<Body>();
        var excludes=new LinkedHashSet<>(w.backgroundExclusions());
        for(var b:w.bodies()){
            if(b.star()){
                String key=b.starKey();
                var pair=stars.motion.measured.get(host.key);
                if(b.key().equals("primary"))key=host.key;
                else if(b.key().equals("secondary")&&pair!=null)key=host==pair.a()?pair.b().key:pair.a().key;
                else if(key==null)for(var row:companions.getOrDefault(host.key,List.of())){
                    if(b.name().equals(row.get("companion_name"))){key=StellarMotion.key(row);break;}
                }
                var src=stars.keys.get(key);
                if(src!=null){
                    excludes.add(key);
                    b=catalogueBody(b.key(),src);
                }
            }
            bodies.add(b);
        }
        return new World(w.salt(),w.hostKey(),w.title(),w.stationKey(),w.solar(),List.copyOf(excludes),List.copyOf(bodies));
    }
    private Body catalogueBody(String key,Stars.Star src){
        String label=targets.star(src.key).name();
        String note="目录恒星";
        if(src.track!=null){
            note=src.track.centre().fittedOrbit()?
                    "采用发表的多星系统轨道。":"根据实测投影间距和位置角建立共距、正面圆轨道近似。";
            if(src.combined)
                note+="子系统按一个联合光源处理。";
        }
        if(!src.optical)note+="缺少独立光学测量。";
        double modulus=src.sun?0:5*log10(src.d/10);
        double g=src.g-modulus-Stars.or(src.ag,0);
        // Use a temperature estimate for incident BP/RP light when the illuminating star lacks that band.
        // Direct stellar observations always preserve the catalogue's missing measurements.
        double bp=Stars.or(src.bp-modulus-Stars.or(src.abp,0),5.03+Bands.mag(src.radius*src.radius*src.spectrum[1]));
        double rp=Stars.or(src.rp-modulus-Stars.or(src.arp,0),4.21+Bands.mag(src.radius*src.radius*src.spectrum[2]));
        Double v=null;
        if(Double.isFinite(src.johnsonV)){
            double a0=Double.isFinite(src.a0)?src.a0:stars.dust.column(ZERO,src.p);
            v=src.johnsonV-modulus-Bands.vExtinction(src.spectrum,a0);
        }
        Orbit orbit=src.track==null?null:src.track.componentOrbit().elements();
        return new Body(key,label,"star","bary","catalogue",note,src.mass*SOLAR_MASS,src.radius*RS,src.temp,
                g,bp,rp,src.lum,0,0,0,"#ffe8bb",orbit,new Spin(24,0,0,0,0,null,null),v,null,src.key);
    }
    String canonical(String key){return aliases.getOrDefault(key,key);}
    boolean canonicalHost(String key){return !aliases.containsKey(key);}
    Set<String> realHosts(){return confirmed.keySet();}
    private Map<String,Body> addKnownCompanions(Stars.Star h,List<Body> bodies,List<String> exclude){
        Map<String,Body> partners=new LinkedHashMap<>();
        for(var r:companions.getOrDefault(h.key,List.of())){
            String key=r.getOrDefault("companion_key",""),rep=r.get("representation"),alias=r.get("suppress_alias_key");
            if(alias!=null&&!alias.isBlank())exclude.add(alias);
            if(rep.equals("barycentre_no_light")||rep.equals("individual_photometry_missing"))continue;
            String sourceKey=StellarMotion.key(r);
            var source=stars.keys.get(sourceKey);
            if(source==null)continue;
            String bodyKey="companion"+(partners.size()+bodies.stream().filter(Body::star).count());
            Body b=catalogueBody(bodyKey,source);
            bodies.add(b);exclude.add(sourceKey);
            if(!key.isBlank())partners.put(key,b);
        }
        return partners;
    }
    private void addSolar(List<Body> bodies){
        for(var m:solar){
            String key=m.get("key"), rawParent=m.get("parent");if("sun".equals(key))continue;
            String parent="sun".equals(rawParent)?"primary":rawParent;
            Orbit orb=new Orbit(num(m,"a_km",0),num(m,"ecc",0),num(m,"inc_deg",0),num(m,"node_deg",0),num(m,"arg_peri_deg",0),num(m,"mean_anomaly_deg",0),num(m,"period_days",0),"ecliptic");
            double ra=num(m,"pole_ra_deg",Double.NaN),dec=num(m,"pole_dec_deg",Double.NaN);
            double tilt=Double.isFinite(ra)&&Double.isFinite(dec)?toDegrees(angle(orient(Z,orb,ECLIPTIC),gal(polar(ra*RAD,dec*RAD)))):0;
            Spin spin=new Spin(num(m,"spin_period_days",orb.periodDays()),tilt,0,num(m,"prime_meridian_deg",0),0,Double.isFinite(ra)?ra:null,Double.isFinite(dec)?dec:null,num(m,"pole_ra_deg_per_century",0),num(m,"pole_dec_deg_per_century",0));
            double mass=num(m,"mass_earth",1.e-8);String kind=parent.equals("primary")?"planet":"moon";
            bodies.add(solid(key,m.getOrDefault("name_zh",m.get("name")),kind,parent,"catalogue","JPL J2000 密切轨道；Bond 反照率来源："+m.getOrDefault("bond_source","类别估计"),mass,num(m,"radius_km",1),num(m,"geometric_albedo",kind.equals("moon")?.18:.35),num(m,"bond_albedo",.3),orb,spin));
        }
    }
    private static Body solid(String key,String name,String type,String parent,String src,String note,double mass,double radius,double geo,double bond,Orbit o,Spin spin){
        String color=type.equals("moon")?"#b9c4cb":mass>30?"#daad84":mass>4?"#87bace":"#bfa789";
        return new Body(key,name,type,parent,src,note,mass,radius,0,0,0,0,0,geo,bond,0,color,o,spin);
    }
    private static double measure(Map<String,String> p,String k,double def){
        for(String prefix:List.of("","comp_"))if(num(p,prefix+k+"lim",0)==0){
            double v=num(p,prefix+k,Double.NaN);if(Double.isFinite(v))return v;
        }return def;
    }
    private void addConfirmed(Stars.Star host,Body primary,List<Body> bodies,Random r){
        for(var p:confirmed.get(host.key)){
            double mass=measure(p,"pl_bmasse",Double.NaN),radius=measure(p,"pl_rade",Double.NaN);
            if(!Double.isFinite(mass))mass=Double.isFinite(radius)?pow(radius,2.4):1;
            if(!Double.isFinite(radius))radius=mass<4?pow(mass,.28):min(12,pow(mass,.48));
            boolean cb="1".equals(p.get("cb_flag"));double central=cb?bodies.stream().filter(Body::star).mapToDouble(Body::massEarth).sum():primary.massEarth();
            double P=measure(p,"pl_orbper",Double.NaN),a=measure(p,"pl_orbsmax",Double.NaN)*AU_KM;
            if(!Double.isFinite(a)&&Double.isFinite(P))a=cbrt(GM_EARTH*central*pow(P*DAY/(2*PI),2));
            if(!Double.isFinite(a))a=AU_KM*sqrt(primary.luminosity());if(!Double.isFinite(P))P=period(a,central+mass);
            double e=clamp(measure(p,"pl_orbeccen",0),0,.99),w=num(p,"planet_arg_peri_deg",measure(p,"pl_orblper",0));
            double tp=measure(p,"pl_orbtper",Double.NaN),transit=measure(p,"pl_tranmid",Double.NaN);
            double M;
            double epoch=num(p,"phase_epoch_jd",Double.NaN),anomaly=num(p,"mean_anomaly_deg",Double.NaN);
            if(Double.isFinite(epoch)&&Double.isFinite(anomaly))M=anomaly+360*(2451545-epoch)/P;
            else if("inferior_conjunction_from_RV".equals(p.get("phase_kind"))&&Double.isFinite(epoch))M=90-w+360*(2451545-epoch)/P;
            else if(Double.isFinite(tp)&&tp>2000000)M=360*(2451545-tp)/P;
            else if(Double.isFinite(transit)&&transit>2000000){double f=(90-w)*RAD,E=2*atan2(sqrt(1-e)*sin(f/2),sqrt(1+e)*cos(f/2));M=(E-e*sin(E))/RAD+360*(2451545-transit)/P;}
            else M=r.nextDouble()*360;
            Orbit o=new Orbit(a,e,measure(p,"pl_orbincl",60),measure(p,"pl_orblnode",0),w,IEEEremainder(M,360),P,"sky");
            String note="NASA 确认行星 · "+p.get("discoverymethod")+"；质量 "+p.getOrDefault("pl_bmassprov","")+"。缺测的轨道朝向、历元、半径、自转和反照率采用模型；ω 随文献约定。";
            bodies.add(solid("p"+bodies.size(),p.get("pl_name"),"planet",cb?"bary":primary.key(),"catalogue",note+p.getOrDefault("element_note",""),mass,radius*RE,.3,.3,o,new Spin(a<.1*AU_KM?P:1,10,0,0,0,null,null)));
        }
    }
    private Body addBinary(StellarMotion.Pair pair,Stars.Star host,List<Body> out,List<String> excludes){
        var other=host==pair.a()?pair.b():pair.a();
        out.clear();out.add(catalogueBody("primary",host));out.add(catalogueBody("secondary",other));
        excludes.add(other.key);return out.get(0);
    }
    private void generate(List<Body> bodies,Random r,int planets,int moons,StellarMotion.Pair bin,Population.Rules cfg){
        Body primary=bodies.get(0);double mass=primary.massEarth();
        double outer=bin==null?Double.POSITIVE_INFINITY:bin.relative().aKm()*(1-bin.relative().e())*.12;
        double start=min(AU_KM*sqrt(primary.luminosity())*.42,outer/(pow(cfg.spacing(),planets-1)*1.1));
        start=max(start,primary.radiusKm()*6);
        for(int j=0;j<planets;j++){
            double a=start*pow(cfg.spacing(),j),e=r.nextDouble()*cfg.eMax(),m=(r.nextDouble()<cfg.giantFraction())?65+r.nextDouble()*160:.25+4*r.nextDouble();
            if(a*(1+e)>outer)break;
            double radius=(m>30?8+r.nextDouble()*3:pow(m,.28))*RE;
            boolean binary=bin!=null;double incl=binary?bin.relative().inc():r.nextDouble()*4,node=binary?bin.relative().node():r.nextDouble()*360;
            Orbit o=new Orbit(a,e,incl,node,r.nextDouble()*360,r.nextDouble()*360,period(a,mass+m),binary?"visual":"ecliptic");
            String key="p"+(j+1);double al=cfg.albedoMin()+(cfg.albedoMax()-cfg.albedoMin())*r.nextDouble();
            bodies.add(solid(key,"行星 "+(j+1),"planet","primary","generated","生成的开普勒轨道",m,radius,al,min(.9,al*(.7+.5*r.nextDouble())),o,new Spin(cfg.spinMinDays()+(cfg.spinMaxDays()-cfg.spinMinDays())*r.nextDouble(),r.nextDouble()*cfg.tiltMax(),r.nextDouble()*360,r.nextDouble()*360,600+5000*r.nextDouble(),null,null)));
            double hill=a*(1-e)*cbrt(m/(3*mass)),limit=hill*.28;
            double inner=radius*max(3.4,2.6*cbrt((m/pow(radius/RE,3))/.55));
            int moonCount=r.nextInt(moons+1);
            for(int k=0;k<moonCount;k++){
                double ma=inner*pow(1.95,k);if(ma>limit)break;double mr=radius*(.025+.065*r.nextDouble()),mm=m*pow(mr/radius,3)*.6;
                double mp=period(ma,m+mm);Orbit mo=new Orbit(ma,.004+.025*r.nextDouble(),incl+r.nextDouble()*3,node,r.nextDouble()*360,r.nextDouble()*360,mp,o.plane());
                bodies.add(solid(key+"m"+(k+1),"卫星 "+(j+1)+"·"+(k+1),"moon",key,"generated","顺行卫星，轨道位于洛希界外与希尔球内",mm,mr,.1+.6*r.nextDouble(),.22,mo,new Spin(mp,1.5,0,r.nextDouble()*360,5000,null,null)));
            }
        }
    }
    List<String> disputed(World world){
        Set<String> names=new HashSet<>();
        for(var list:confirmed.values())for(var p:list)if("1".equals(p.get("pl_controv_flag")))names.add(p.get("pl_name"));
        return world.bodies().stream().filter(b->names.contains(b.name())).map(Body::key).toList();
    }
    int confirmedHosts(){return confirmed.size();}
}
