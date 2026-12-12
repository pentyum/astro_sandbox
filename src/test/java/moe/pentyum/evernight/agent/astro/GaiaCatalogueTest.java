package moe.pentyum.evernight.agent.astro;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import static moe.pentyum.evernight.agent.astro.CatalogDetector.Band;
import static moe.pentyum.evernight.agent.astro.Vec.*;
import static org.junit.jupiter.api.Assertions.*;

/** The optional fixture is Gaia NESTED level 5, cell 4864 (see README). */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named="ASTRO_DB_TESTS",matches="1")
@EnabledIfEnvironmentVariable(named="ASTRO_GAIA_TESTS",matches="1")
@Transactional
class GaiaCatalogueTest {
    @Autowired GaiaCatalogue gaia;
    @Autowired Sky sky;
    @Autowired JdbcTemplate db;
    @Autowired WorldStore worlds;
    @Autowired RunJournal journal;
    @Autowired RunArchives archives;
    @Autowired Population population;
    @Autowired Accounts accounts;
    @Autowired JsonMapper json;
    @Autowired TargetIndex targets;

    @Test void matchesRawTileInThreeBandsWithoutDuplicatingResidentStars(){
        int count=sky.stars.all.size();
        long lo=4864L<<49,hi=4865L<<49;
        var eye=new Stars.Eye(ZERO,ZERO,ZERO);
        var axis=gal(polar(0,1.194*RAD));
        for(var band:List.of(Band.G,Band.BP,Band.RP)){
            String column=switch(band){case G->"g.phot_g_mean_mag";case BP->"p.phot_bp_mean_mag";default->"p.phot_rp_mean_mag";};
            var expected=db.queryForList("""
                SELECT g.source_id FROM gaia_source g JOIN gaia_photometry p USING(source_id)
                WHERE g.source_id>=? AND g.source_id<? AND g.phot_g_mean_mag IS NOT NULL AND
                """+column+"<=12",String.class,lo,hi);
            assertFalse(expected.isEmpty());
            var candidates=gaia.candidates(eye,axis,3,0,60,band,12,false);
            var actual=new HashSet<String>();
            for(var star:candidates)assertTrue(actual.add(star.key),star.key);
            assertTrue(actual.containsAll(expected),band.toString());
            assertEquals(count,sky.stars.all.size());
            assertNull(sky.stars.keys.get("2738614363615548032"));
        }
        assertSame(sky.stars.all,gaia.candidates(eye,axis,3,0,60,Band.V,16,false));
        assertSame(sky.stars.all,gaia.candidates(eye,axis,60,0,60,Band.G,2,true));
    }

    @Test void zeroNoiseReadsAcrossPagesAndRejectsOverflowWithoutTruncation(){
        var eye=new Stars.Eye(ZERO,ZERO,ZERO);
        var center=gal(polar(0,1.194*RAD));
        var reference=db.queryForList("""
                SELECT source_id FROM gaia_source WHERE source_id>=? AND source_id<? AND phot_g_mean_mag IS NOT NULL
                """,String.class,4864L<<49,4865L<<49);
        assertTrue(reference.size()>8192);
        var candidates=gaia.candidates(eye,center,3,0,60,Band.G,Double.POSITIVE_INFINITY,false);
        var seen=new HashSet<String>();
        for(var star:candidates)assertTrue(seen.add(star.key));
        assertTrue(seen.containsAll(reference));
        var restricted=new GaiaCatalogue(db,sky.stars,new org.springframework.mock.env.MockEnvironment()
                .withProperty("ASTRO_GAIA_CANDIDATES","2"));
        var failure=assertThrows(org.springframework.web.server.ResponseStatusException.class,
                ()->restricted.candidates(eye,center,3,0,60,Band.G,12,false));
        assertTrue(failure.getReason().contains("--mag"));
    }

    @Test void timeoutAfterFirstPageFailsTheWholeExposure(){
        var interrupted=new JdbcTemplate(db.getDataSource()){
            private int pages;
            @Override public <T> T query(org.springframework.jdbc.core.PreparedStatementCreator statement,
                                         org.springframework.jdbc.core.ResultSetExtractor<T> extract){
                if(++pages==2)throw new org.springframework.dao.QueryTimeoutException("fixture timeout");
                return super.query(statement,extract);
            }
        };
        var catalogue=new GaiaCatalogue(interrupted,sky.stars,new org.springframework.mock.env.MockEnvironment());
        var failure=assertThrows(org.springframework.web.server.ResponseStatusException.class,
                ()->catalogue.candidates(new Stars.Eye(ZERO,ZERO,ZERO),gal(polar(0,1.194*RAD)),3,
                        0,60,Band.G,Double.POSITIVE_INFINITY,false));
        assertEquals(503,failure.getStatusCode().value());
        assertTrue(failure.getReason().contains("超时"));
    }

    @Test void distantObserverCanRecoverSourceFromDifferentCatalogueCell(){
        String key="2738614363615548032";
        Vec origin=gal(Y).mul(10);
        var eye=new Stars.Eye(origin,ZERO,origin);
        var star=gaia.find(key);
        var aim=Stars.emission(star,eye,0).offsetPc().unit();
        assertTrue(angle(aim,star.u)>RAD);
        var candidates=gaia.candidates(eye,aim,.1,0,60,Band.G,10,false);
        assertTrue(candidates.stream().anyMatch(s->s.key.equals(key)));
    }

    @Test void faintStarSurvivesFilteringRetryReferencesAndArchiveLookup(){
        String key="2738614363615548032",ref="star:"+key;
        var source=gaia.find(key);
        assertNotNull(source);
        assertEquals(9.084013,source.g,1e-5);
        assertTrue(Double.isNaN(source.johnsonV));
        var opts=json.readValue("""
            {"area":"solar","target":"planet","realOnly":true,"allowDaylightObservation":true,
            "fluxNoisePercent":0.01,"photometricNoise":false,"astrometricNoise":false,"seeingEnabled":false}
            """,GameOptions.class);
        var solar=population.draw(opts);
        var earth=new SystemModel.World(solar.salt(),solar.hostKey(),solar.title(),"earth",true,solar.backgroundExclusions(),solar.bodies());
        int lon=0;
        while(lon<360 && sky.locate(sky.context(earth,0,0,lon),ref).alt_deg()<35)lon+=30;
        assertTrue(lon<360);
        var target=sky.locate(sky.context(earth,0,0,lon),ref);
        assertEquals(ref,targets.search(earth,"Gaia DR3 "+key).getFirst().ref());
        var keys=worlds.save(earth,ObservationRules.startingAt(opts,0,lon));
        var agentKey=accounts.createKey(1,"Gaia test");
        var agent=accounts.agent("Bearer "+accounts.secret(1,agentKey.id()));
        var registration=journal.register(worlds.room(keys.gameId(),false).owner(),agent,"192.0.2.1",new RunJournal.Registration("深场","test","test"));
        String run=(String)registration.get("runId");
        var input=json.createObjectNode().put("type","observation").put("thought","测光").put("reason","暗星")
                .put("az",target.az_deg()).put("alt",target.alt_deg()).put("mag",8);
        journal.submit(run,"192.0.2.1","filter",json.treeToValue(input,RunProtocol.Action.class));
        assertTrue(Arrays.stream(archives.frame(run,1)).noneMatch(r->ref.equals(r.ref())));
        input.remove("mag");
        var action=json.treeToValue(input,RunProtocol.Action.class);
        var reply=journal.submit(run,"192.0.2.1","auto",action);
        assertTrue(reply.observation().limitingMag()>10);
        assertNull(reply.observation().mag());
        var rows=Arrays.stream(archives.frame(run,2)).filter(r->ref.equals(r.ref())).toList();
        assertEquals(1,rows.size());
        var row=rows.getFirst();
        assertEquals("Gaia DR3 "+key,row.name());
        assertTrue(reply.observation().sources().get(row.number().ordinal()-1).mag_g()>9);
        assertFalse(json.writeValueAsString(reply).contains(key));
        assertEquals(reply,journal.submit(run,"192.0.2.1","auto",action));
        assertNotNull(archives.frameTarget(run,2,ref).distance_pc());
        var repeat=json.treeToValue(json.createObjectNode().put("type","observation").put("thought","复测")
                .put("reason","目标 #"+row.number().wireValue()).put("mag",10),RunProtocol.Action.class);
        var next=journal.submit(run,"192.0.2.1","repeat",repeat).observation();
        assertEquals(row.az(),next.az());
        assertTrue(next.sources().stream().allMatch(s->s.mag_g()<=10));
        assertTrue(Arrays.stream(archives.frame(run,3)).anyMatch(r->ref.equals(r.ref())&&r.number()!=null));
    }
}
