package moe.pentyum.evernight.agent.astro;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import static java.lang.Math.*;
import static org.junit.jupiter.api.Assertions.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

@EnabledIfEnvironmentVariable(named="ASTRO_DB_TESTS",matches="1")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
class StellarCatalogueTest {
    @Autowired Stars stars;
    @Autowired Sky sky;
    @Autowired WorldFactory factory;
    @Autowired TargetIndex names;
    static final String PROXIMA="5853498713190525696", A="CNS5:3627", B="5877748442128924544";
    static final Stars.Eye SUN=new Stars.Eye(ZERO,ZERO,ZERO);
    Stars.Light light(String key,Stars.Eye eye,double t){
        return stars.observe(List.of(stars.keys.get(key)),eye,t,Double.POSITIVE_INFINITY,dir->true,Set.of()).getFirst();
    }
    @Test void missingDistancesUseTheSameExtinctionBeforeAndAfterCacheWarmup() throws Exception {
        var subset=stars.all.stream().filter(s->!Double.isFinite(s.d)&&!Double.isFinite(s.a0)&&s.g<=8).toList();
        assertFalse(subset.isEmpty());
        java.util.function.Function<Vec,List<Stars.Light>> read=origin->
                stars.observe(subset,new Stars.Eye(origin,ZERO,origin),0,99,d->true,Set.of());
        var first=read.apply(ZERO);
        var away=read.apply(X);
        for(int i=2;i<=10;i++)read.apply(X.mul(i));
        assertEquals(first,read.apply(ZERO));
        try(var executor=java.util.concurrent.Executors.newFixedThreadPool(4)){
            var results=new ArrayList<java.util.concurrent.Future<List<Stars.Light>>>();
            for(int i=0;i<8;i++){
                var origin=i%2==0?X:ZERO;
                results.add(executor.submit(()->read.apply(origin)));
            }
            for(int i=0;i<results.size();i++)assertEquals(i%2==0?away:first,results.get(i).get());
        }
    }

    @Test void alphaCentauriMatchesTheDirectionAndMotionOfTheObservedBinary(){
        // Akeson et al. Table 3, 2019 July 16. Relative positions remove annual parallax.
        double t=(2458680.5-2451545)*86400;
        var a=light(A,SUN,t);var b=light(B,SUN,t);
        var axes=StellarMotion.visual(a.dir());
        double separation=angle(a.dir(),b.dir())/RAD*3600;
        double pa=(toDegrees(atan2(b.dir().dot(axes.y()),b.dir().dot(axes.x())))+360)%360;
        assertEquals(5.21,separation,.06);
        assertEquals(342.9,pa,1);
        assertEquals(-5.25,b.radialVelocity()-a.radialVelocity(),.10);
        assertNull(stars.astrometry(a.source(),SUN,t).catalogue_radial_velocity_kms());
        double deltaFromProxima=Stars.physical(a.source(),t).p().sub(Stars.physical(stars.keys.get(PROXIMA),t).p()).len()/AU_KM;
        assertTrue(deltaFromProxima>12000&&deltaFromProxima<14000,"outer separation AU "+deltaFromProxima);
    }
    @Test void stationAndCatalogueUseTheSameLightForAllThreeAlphaCentauriComponents(){
        var w=factory.build(stars.keys.get(PROXIMA),GenerationRules.defaults(),91);
        var seen=new HashSet<String>();
        for(int lon=0;lon<360;lon+=60){
            var c=sky.context(w,0,20,lon);
            var refs=new HashMap<String,String>();
            var rows=new ArrayList<Sky.Row>();
            sky.local(c,ray->true,99,refs,rows::add);
            for(var row:rows){
                var body=w.body(refs.get(row.id()).substring(5));
                if(!body.star()||row.alt_deg()<5)continue;
                seen.add(body.starKey());
                var q=light(body.starKey(),c.eye(),0);
                assertEquals(0,angle(q.dir(),Sky.pointing(c.site(),row.az_deg(),row.alt_deg())),1e-13);
                assertEquals(q.g(),row.mag_g(),1e-9);assertEquals(q.bp(),row.mag_bp());assertEquals(q.rp(),row.mag_rp());
                assertEquals(q.johnsonV(),row.mag_v());assertEquals(q.diameter(),row.angular_diameter_arcsec(),1e-9);
                assertEquals(q.radialVelocity(),row.radial_velocity_kms());assertEquals(q.source().spec,row.spectral_type());
                assertEquals(names.star(body.starKey()).name(),body.name());
                assertEquals(stars.astrometry(q.source(),c.eye(),0),sky.astrometry(c,"body:"+body.key()));
            }
            double separation=angle(light(A,c.eye(),0).dir(),light(B,c.eye(),0).dir())/RAD;
            assertTrue(separation>.01&&separation<.2,"separation from Proxima "+separation);
        }
        assertEquals(Set.of(PROXIMA,A,B),seen);
        assertEquals("南门二A",names.star(A).name());
        var matches=names.search(w,"Alpha Centauri A");
        assertTrue(matches.stream().anyMatch(x->x.ref().startsWith("body:")&&x.name().equals("南门二A")));
    }
    @Test void widePairsAndCombinedSourcesHaveOneIdentityAndMatchTheirReferenceEpoch(){
        for(var e:stars.motion.companions.entrySet()){
            var world=factory.build(stars.keys.get(e.getKey()),GenerationRules.defaults(),83);
            Set<String> ids=new HashSet<>();
            for(var body:world.bodies())if(body.star()){
                assertTrue(ids.add(body.starKey()));assertTrue(world.backgroundExclusions().contains(body.starKey()));
                assertEquals(body.name(),names.star(body.starKey()).name());
            }
            for(var row:e.getValue()){
                var key=StellarMotion.key(row);
                if(key.isEmpty())continue;
                assertTrue(ids.contains(key));
                if(e.getKey().equals(PROXIMA)||!stars.keys.get(key).optical)continue;
                double t=(Double.parseDouble(row.get("astrometry_epoch_jy"))-2000)*YEAR;
                var a=light(e.getKey(),SUN,t);var b=light(key,SUN,t);
                var axes=StellarMotion.visual(a.dir());
                double pa=toDegrees(atan2(b.dir().dot(axes.y()),b.dir().dot(axes.x())));
                // GJ 896 uses a fitted orbit; the other wide pairs are anchored at their listed projection.
                double sep=Double.parseDouble(row.get("sep_arcsec"));
                assertEquals(sep,angle(a.dir(),b.dir())/RAD*3600,max(.15,sep*.006),key);
                assertEquals(0,IEEEremainder(pa-Double.parseDouble(row.get("position_angle_deg")),360),1.4,key);
                if(e.getKey().equals("2824770686019003904"))assertTrue(b.radialVelocity()>a.radialVelocity());
            }
        }
        assertFalse(stars.keys.containsKey("5975663422846187008"));
        assertTrue(stars.keys.containsKey("5153091836072107008"));
        var noOptical=stars.keys.get("2940856402123426176/GJ 229 BaBb");
        assertTrue(stars.observe(List.of(noOptical),SUN,0,Double.POSITIVE_INFINITY,d->true,Set.of()).isEmpty());
        assertEquals("DA2",stars.keys.get("2947050466531873024").spec);
        assertSame(stars.byHip.get(104214).track.centre(),stars.byHip.get(104217).track.centre());
    }
    @Test void ordinaryHighProperMotionStarReturnsToItsOwnCatalogueEpoch(){
        var s=stars.byHip.get(87937); // Barnard's Star
        assertNull(s.track);
        var reference=light(s.key,SUN,(s.epoch-2000)*YEAR);
        assertEquals(0,angle(s.u,reference.dir()),1e-13);assertEquals(s.g,reference.g(),1e-12);
        var earlier=light(s.key,SUN,(s.epoch-2016)*YEAR);
        assertTrue(angle(earlier.dir(),reference.dir())>100*RAD/3600);
    }
}
