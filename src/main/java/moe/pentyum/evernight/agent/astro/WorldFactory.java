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
    private final Map<String,List<Map<String,String>>> confirmed=new HashMap<>();
    private final List<Map<String,String>> solar;
    private final Map<String,Ellipsoid> solarShapes=new HashMap<>();
    private final Map<String,List<Map<String,String>>> companions=new HashMap<>();
    private final Map<String,String> aliases=new HashMap<>();
    private final List<Stars.Star> pool;
    private final java.security.SecureRandom random=new java.security.SecureRandom();
    WorldFactory(Stars stars,Environment env)throws IOException{
        this.stars=stars;
        Path dir=Path.of(env.getProperty("ASTRO_REFERENCE","/mnt/data/yaoyao/astro-catalog-import/observer-reference"));
        for(Map<String,String> p:tsv(Files.newBufferedReader(dir.resolve("confirmed_planets.tsv"))))
            confirmed.computeIfAbsent(p.get("star_key"),k->new ArrayList<>()).add(p);
        solar=tsv(new InputStreamReader(Objects.requireNonNull(getClass().getResourceAsStream("/solar-bodies.tsv"))));
        for(var row:solar)solarShapes.put(row.get("key"),new Ellipsoid(
                Double.parseDouble(row.get("axis_a_km")),Double.parseDouble(row.get("axis_b_km")),Double.parseDouble(row.get("axis_c_km"))));
        for(var row:tsv(Files.newBufferedReader(dir.resolve("confirmed_companions.tsv")))){
            String host=row.get("host_key"),other=row.get("companion_key");
            companions.computeIfAbsent(host,k->new ArrayList<>()).add(row);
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
        Body primary=primaryStar(s,hostName);
        bodies.add(primary);
        if(s.sun) addSolar(bodies);
        else{
            Binary binary=binary(s);
            if(binary!=null){
                primary=addBinary(binary,s,bodies,excludes);
                hostName=binary.name;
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
        return withJohnsonV(withShapes(new World(seed,s.key,hostName,first,s.sun,List.copyOf(excludes),List.copyOf(bodies))));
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
    private Body primaryStar(Stars.Star s,String name){
        return star("primary",s.sun?"太阳":name,s,s.mass,s.radius,s.lum,s.temp,null);
    }
    // Restore the catalogue primary at the barycentre when importing an old simulated binary into a new game.
    World forNewGame(World world){
        if(world.bodies().stream().noneMatch(b->b.key().equals("secondary")&&b.star()&&b.origin().equals("generated")))return world;
        var host=Objects.requireNonNull(stars.keys.get(world.hostKey()));
        if(binary(host)!=null)return world; // A measured binary can lack a separate photometry row.
        String name=systemName(host);
        var bodies=new ArrayList<Body>();
        bodies.add(primaryStar(host,name));
        for(var body:world.bodies())if(!body.key().equals("primary")&&!body.key().equals("secondary"))bodies.add(body);
        return new World(world.salt(),host.key,name,world.stationKey(),world.solar(),world.backgroundExclusions(),List.copyOf(bodies));
    }
    // Enrich frozen generations and older world snapshots without regenerating their orbits or bodies.
    World withJohnsonV(World w){
        var host=stars.keys.get(w.hostKey());
        var bodies=new ArrayList<Body>();
        for(var b:w.bodies()){
            if(b.star() && b.absV()==null){
                Stars.Star source=null;
                if(b.key().equals("primary"))source=host;
                else if(b.key().equals("secondary") && host!=null){
                    var pair=binary(host);
                    if(pair!=null)source=stars.keys.get(host.key.equals(pair.aKey)?pair.bKey:pair.aKey);
                }else{
                    for(var row:companions.getOrDefault(w.hostKey(),List.of()))
                        if(b.name().equals(row.get("companion_name")))source=stars.keys.get(row.get("companion_key"));
                }
                if(source!=null && Double.isFinite(source.johnsonV)){
                    if(source.sun)b=b.withV(Bands.SUN_V);
                    else {
                        Stars.Star anchor=Double.isFinite(source.d)?source:host;
                        if(anchor!=null && anchor.d>0 && Double.isFinite(anchor.d)){
                            double a0=Double.isFinite(source.a0)?source.a0:stars.dust.column(Vec.ZERO,anchor.p);
                            b=b.withV(source.johnsonV-5*log10(anchor.d/10)-Bands.vExtinction(source.spectrum,a0));
                        }
                    }
                }
            }
            bodies.add(b);
        }
        return new World(w.salt(),w.hostKey(),w.title(),w.stationKey(),w.solar(),w.backgroundExclusions(),List.copyOf(bodies));
    }
    static Body star(String key,String name,Stars.Star s,double mass,double radius,double lum,double t,Orbit orbit){
        double[] model=Bands.spectrum(t);
        double g=s==null?4.67+Bands.mag(radius*radius*model[0]):s.sun?4.67:s.g-5*log10(s.d/10)-Stars.or(s.ag,0);
        double bp=s!=null&&Double.isFinite(s.bp)?(s.sun?s.bp:s.bp-5*log10(s.d/10)-Stars.or(s.abp,0)):5.03+Bands.mag(radius*radius*model[1]);
        double rp=s!=null&&Double.isFinite(s.rp)?(s.sun?s.rp:s.rp-5*log10(s.d/10)-Stars.or(s.arp,0)):4.21+Bands.mag(radius*radius*model[2]);
        return new Body(key,name,"star","bary","catalogue","恒星光度与半径模型",mass*SOLAR_MASS,radius*RS,t,g,bp,rp,lum,0,0,0,"#ffe8bb",orbit,new Spin(24,0,0,0,0,null,null));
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
            double separation=num(r,"projected_au",0);if(separation<=0)continue;
            Stars.Star s=stars.keys.get(key);
            double mass=num(r,"mass_msun",s!=null?s.mass:.1),rad=num(r,"radius_rsun",s!=null?s.radius:.15);
            double lum=num(r,"luminosity_lsun",s!=null?s.lum:0),T=s!=null?s.temp:lum>0?5772*pow(lum/(rad*rad),.25):2300;
            String bodyKey="companion"+(partners.size()+bodies.stream().filter(Body::star).count());
            double a=num(r,"semimajor_au",separation),P=num(r,"period_yr",period(a*AU_KM,(h.mass+mass)*SOLAR_MASS)/365.25);
            double pa=num(r,"position_angle_deg",0),M=-360*(num(r,"astrometry_epoch_jy",2016)-2000)/P;
            String parent="primary",note="目录确认的伴星。宽轨道以实测投影间距、位置角和共距近似定位，未测倾角采用正面圆轨道。";
            Orbit orbital=new Orbit(a*AU_KM,0,0,pa,0,M,P*365.25,"sky");
            if(h.key.equals("5853498713190525696")&&key.equals("5877748442128924544")&&partners.containsKey("CNS5:3627")){
                parent=partners.get("CNS5:3627").key();
                orbital=new Orbit(23.298837*AU_KM,.51947,79.243,205.073,231.519,360*(2000-1955.564)/79.762,79.762*365.25,"sky");
                note="南门二 AB 实测相对轨道；与比邻星的外层轨道采用投影近似。";
            }
            Body b=star(bodyKey,r.get("companion_name"),s,mass,rad,lum,T,orbital);
            double mod=5*log10(h.d/10),mg=s==null?num(r,"g_mag",99+mod)-mod:b.absG();
            double mb=s==null?num(r,"bp_mag",99+mod)-mod:b.absBP(),mr=s==null?num(r,"rp_mag",99+mod)-mod:b.absRP();
            if(rep.contains("subsystem")||rep.startsWith("combined"))note+="未分解子系统按联合光源处理。";
            if(rep.equals("infrared_subsystem_position"))note+="缺少独立光学测量，忽略其光学照明。";
            b=new Body(b.key(),b.name(),"star",parent,"catalogue",note,b.massEarth(),b.radiusKm(),T,mg,mb,mr,lum,0,0,0,b.colour(),orbital,b.spin());
            bodies.add(b);if(!key.isBlank()){partners.put(key,b);exclude.add(key);}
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
    record Binary(String name,String aKey,String bKey,double mA,double mB,double rA,double rB,double lA,double lB,double a,double P,double e,double i,double node,double w,double tp){}
    private static Binary binary(Stars.Star s){
        if(s.hip==71683||s.hip==71681)return new Binary("南门二 AB","CNS5:3627","5877748442128924544",1.0788,.9092,1.2175,.8591,1.5059,.4981,23.298837,79.762,.51947,79.243,205.073,231.519,1955.564);
        if(s.hip==32349||s.key.equals("2947050466531873024"))return new Binary("天狼星 AB","CNS5:1676","2947050466531873024",2.063,1.018,1.7144,.008098,24.74,.02448,19.782792,50.1284,.59142,136.336,45.400,149.161,1994.5715);
        if(s.hip==104214||s.hip==104217)return new Binary("天鹅座 61 AB","1872046609345556480","1872046574983497216",.69,.605,.665,.595,.153,.085,86.76,707.1,.4424,52.99,355.73,330.61,2396.854209445585);
        return null;
    }
    private Body addBinary(Binary bin,Stars.Star host,List<Body> out,List<String> excludes){
        boolean swap=host.key.equals(bin.bKey);double sum=bin.mA+bin.mB,M=360*(2000-bin.tp)/bin.P;out.clear();
        for(int j=0;j<2;j++){
            boolean a=(j==0)!=swap;double m=a?bin.mA:bin.mB,rr=a?bin.rA:bin.rB,ll=a?bin.lA:bin.lB;String sk=a?bin.aKey:bin.bKey;
            Stars.Star src=stars.keys.get(sk);if(!excludes.contains(sk))excludes.add(sk);
            Orbit orb=new Orbit(bin.a*AU_KM*(sum-m)/sum,bin.e,bin.i,bin.node,bin.w+(a?180:0),M,bin.P*365.25,"sky");
            out.add(star(j==0?"primary":"secondary",bin.name+(a?" · A":" · B"),src,m,rr,ll,5772*pow(ll/(rr*rr),.25),orb));
        }return out.get(0);
    }
    private void generate(List<Body> bodies,Random r,int planets,int moons,Binary bin,Population.Rules cfg){
        Body primary=bodies.get(0);double mass=primary.massEarth();
        double outer=bin==null?Double.POSITIVE_INFINITY:bin.a*AU_KM*(1-bin.e)*.12;
        double start=min(AU_KM*sqrt(primary.luminosity())*.42,outer/(pow(cfg.spacing(),planets-1)*1.1));
        start=max(start,primary.radiusKm()*6);
        for(int j=0;j<planets;j++){
            double a=start*pow(cfg.spacing(),j),e=r.nextDouble()*cfg.eMax(),m=(r.nextDouble()<cfg.giantFraction())?65+r.nextDouble()*160:.25+4*r.nextDouble();
            if(a*(1+e)>outer)break;
            double radius=(m>30?8+r.nextDouble()*3:pow(m,.28))*RE;
            boolean binary=bin!=null;double incl=binary?bin.i:r.nextDouble()*4,node=binary?bin.node:r.nextDouble()*360;
            Orbit o=new Orbit(a,e,incl,node,r.nextDouble()*360,r.nextDouble()*360,period(a,mass+m),binary?"sky":"ecliptic");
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
