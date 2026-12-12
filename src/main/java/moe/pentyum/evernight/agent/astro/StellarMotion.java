package moe.pentyum.evernight.agent.astro;

import moe.pentyum.evernight.agent.astro.catalog.CatalogueRows;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;
import static moe.pentyum.evernight.agent.astro.catalog.CatalogueRows.num;

/** Catalogue epochs and visual orbits are tabulated at reception in the Solar System. */
final class StellarMotion {
    record Term(Orbit orbit, Axes axes, double scale) {
        State at(double t){return SystemModel.orbit(orbit,t,axes).scaled(scale);}
        Orbit elements(){
            return new Orbit(abs(scale)*orbit.aKm(),orbit.e(),orbit.inc(),orbit.node(),orbit.peri()+(scale<0?180:0),
                    orbit.mean(),orbit.periodDays(),orbit.plane());
        }
    }
    record Centre(State anchor,double epoch,double lightSeconds,boolean knownRV,boolean fittedOrbit) {}
    record Track(Centre centre,List<Term> terms) {
        Term componentOrbit(){return terms.getLast();}
        State at(double t){
            var centreState=centre.anchor();
            State p=new State(centreState.p().add(centreState.v().mul(t-centre.epoch())),centreState.v());
            for(var term:terms)p=p.add(term.at(t));
            return p;
        }
    }
    record Pair(String name, Stars.Star a, Stars.Star b, Orbit relative){}
    final Map<String,Pair> measured=new HashMap<>();
    final Map<String,String> aliases=new HashMap<>();
    final Map<String,List<Map<String,String>>> companions=new LinkedHashMap<>();
    private static List<Map<String,String>> resource(String name)throws IOException{
        return CatalogueRows.tsv(new InputStreamReader(Objects.requireNonNull(StellarMotion.class.getResourceAsStream("/"+name)),StandardCharsets.UTF_8));
    }
    static String key(Map<String,String> row){
        if(!row.get("companion_key").isBlank())return row.get("companion_key");
        if(row.get("representation").equals("infrared_subsystem_position"))return row.get("host_key")+"/"+row.get("companion_name");
        return row.get("external_gaia_id");
    }
    static Axes visual(Vec u){
        Axes sky=skyPlane(u);
        return new Axes(sky.x(),sky.y(),u);
    }
    static Orbit relative(double a,double period,double e,double i,double node,double omega,double tp){
        return new Orbit(a*AU_KM,e,i,node,omega,360*(2000-tp)/period,period*365.25,"visual");
    }
    private static double value(Map<String,String> r,String key){return Double.parseDouble(r.get(key));}
    StellarMotion(Stars stars,List<Map<String,String>> rows)throws IOException{
        for(var r:resource("known_binary_components.tsv")){
            var s=Objects.requireNonNull(stars.keys.get(r.get("star_key")),r.get("star_key"));
            s.catalogueAliases=r.get("system").replace('_',' ')+" "+r.get("component");
            s.mass=value(r,"mass_msun");s.radius=num(r,"radius_rsun",s.radius);s.lum=num(r,"luminosity_lsun",s.lum);
            s.temp=num(r,"teff_K",s.temp);s.spectrum=Bands.spectrum(s.temp);
            if(!r.get("spectral_type").isBlank())s.spec=r.get("spectral_type");
        }
        for(var r:resource("known_binary_orbits.tsv")){
            var a=stars.keys.get(r.get("primary_key"));var b=stars.keys.get(r.get("secondary_key"));
            String system=r.get("system");
            Orbit orbit=relative(value(r,"a_au"),value(r,"period_jy"),value(r,"eccentricity"),value(r,"inclination_deg"),
                    value(r,"node_PA_east_of_north_deg"),value(r,"omega_secondary_deg"),value(r,"periastron_jyear"));
            var pair=new Pair(r.get("display_name"),a,b,orbit);
            a.catalogName=pair.name().replace(" AB"," A");b.catalogName=pair.name().replace(" AB"," B");
            measured.put(a.key,pair);measured.put(b.key,pair);
            double distance=1000/value(r,"parallax_mas");
            if(system.equals("alpha_cen"))alphaCentauri(pair,stars.keys.get("5853498713190525696"),distance);
            else pair(a,b,orbit,distance,true);
        }
        for(var r:rows){
            var host=stars.keys.get(r.get("host_key"));
            companions.computeIfAbsent(host.key,k->new ArrayList<>()).add(r);
            host.catalogName=r.get("hostname");
            String key=key(r),alias=r.get("suppress_alias_key");
            if(!alias.isBlank())aliases.put(alias,key);
            if(key.isBlank())continue;
            var other=stars.keys.get(key);
            if(other==null)other=stars.supplement(key,r,host);
            other.catalogName=r.get("companion_name");
            other.combined=r.get("representation").contains("subsystem")||r.get("representation").startsWith("combined");
            if((other.spec==null||other.spec.isBlank())&&!r.get("spectral_type").isBlank())other.spec=r.get("spectral_type");
            if(other.track!=null)continue; // Reciprocal listings and components of the measured triple.
            double a=value(r,"projected_au"),period=num(r,"period_yr",SystemModel.period(a*AU_KM,(host.mass+other.mass)*SOLAR_MASS)/365.25);
            // No measured line-of-sight separation: match the observed separation and PA at this epoch.
            var orbit=relative(a,period,0,0,value(r,"position_angle_deg"),0,value(r,"astrometry_epoch_jy"));
            pair(host,other,orbit,host.d,false);
        }
    }
    private static void attach(Stars.Star s,Centre centre,Term... terms){
        s.track=new Track(centre,List.of(terms));
        var ref=s.track.at((s.epoch-2000)*YEAR);
        s.p=ref.p().mul(1/PC_KM);s.d=s.p.len();s.u=s.p.unit();s.v=ref.v();
    }
    private static void pair(Stars.Star a,Stars.Star b,Orbit orbit,double distance,boolean fitted){
        double total=a.mass+b.mass,t=(a.epoch-2000)*YEAR;
        Axes axes=visual(a.u);
        Term primary=new Term(orbit,axes,-b.mass/total),secondary=new Term(orbit,axes,a.mass/total);
        double radial=a.radial;
        if(!Double.isFinite(radial))radial=Double.isFinite(b.radial)?b.radial-SystemModel.orbit(orbit,t,axes).v().dot(a.u):0;
        State observed=new State(a.u.mul(distance*PC_KM),a.u.mul(radial).add(a.proper.mul(distance*PC_KM)));
        Centre centre=new Centre(observed.add(primary.at(t).scaled(-1)),t,distance*PC_KM/C,
                Double.isFinite(a.radial)||Double.isFinite(b.radial),fitted);
        attach(a,centre,primary);attach(b,centre,secondary);
    }
    private static void alphaCentauri(Pair ab,Stars.Star c,double distance){
        // Akeson et al. 2021, Tables 9 and 10. The outer elements give Proxima relative to AB.
        double t=19.5*YEAR,ra=219.85892215*RAD,dec=-60.83163195*RAD;
        Vec u=gal(polar(ra,dec));Axes axes=visual(u);
        Vec v=u.mul(-22.3796).add(axes.y().mul(-3639.95*MAS/YEAR*distance*PC_KM)).add(axes.x().mul(700.40*MAS/YEAR*distance*PC_KM));
        double massAB=ab.a.mass+ab.b.mass,total=massAB+c.mass;
        Orbit outer=relative(8200,511000,.497,124.9,165,151,2019.5+278000);
        Term abReflex=new Term(outer,axes,-c.mass/total);
        Centre centre=new Centre(new State(u.mul(distance*PC_KM),v).add(abReflex.at(t).scaled(-1)),t,distance*PC_KM/C,true,true);
        attach(ab.a,centre,abReflex,new Term(ab.relative,axes,-ab.b.mass/massAB));
        attach(ab.b,centre,abReflex,new Term(ab.relative,axes,ab.a.mass/massAB));
        attach(c,centre,new Term(outer,axes,massAB/total));
    }
}
