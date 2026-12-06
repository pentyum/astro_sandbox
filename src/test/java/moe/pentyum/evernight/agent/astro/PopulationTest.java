package moe.pentyum.evernight.agent.astro;
import static org.junit.jupiter.api.Assertions.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

@EnabledIfEnvironmentVariable(named="ASTRO_DB_TESTS",matches="1")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@Transactional
class PopulationTest {
    @Autowired Population pop;@Autowired JdbcTemplate db;@Autowired WorldStore store;
    private static WorldFactory.Options options(String area,String target,boolean real,String host){return new WorldFactory.Options(area,target,real,null,null,null,host,null,null);}
    private void assertNoGeneratedStars(long generation){
        assertEquals(0,db.queryForObject("""
                SELECT COUNT(*) FROM observatory_system s JOIN JSON_TABLE(s.model,'$.bodies[*]'
                    COLUMNS(kind VARCHAR(12) PATH '$.kind', origin VARCHAR(24) PATH '$.origin')) b
                WHERE s.generation=? AND b.kind='star' AND b.origin='generated'""",Integer.class,generation));
    }
    @Test void copyingAnOldSphericalRoomUsesTheCatalogueShapeWithoutChangingItsArchive(){
        long generation=pop.info().version();
        String host=db.queryForObject("SELECT host_key FROM observatory_system WHERE generation=? AND real_planets=0 AND planets>0 LIMIT 1",String.class,generation);
        var fresh=pop.draw(options("extra","planet",false,host));
        var keys=store.save(fresh);
        int i=fresh.bodies().indexOf(fresh.station());
        byte[] owner=store.inviteOwner(keys.agentKey());
        db.update("UPDATE observatory_world SET settings=JSON_REMOVE(settings,?) WHERE owner_hash=?","$.bodies["+i+"].shape",owner);
        var old=store.runWorld(owner);
        assertNull(old.world().station().shape());
        assertTrue(old.world().station().surface().spherical());
        var copy=store.open(old.world(),old.rule());
        assertEquals(fresh.station().shape(),store.ownerGame(copy.keys().ownerKey()).world().station().shape());
        assertNull(store.runWorld(owner).world().station().shape());
    }
    @Test void stableDrawsAndFrozenKnownSystems(){
        var info=pop.info();assertNoGeneratedStars(info.version());
        String host=db.queryForObject("SELECT host_key FROM observatory_system WHERE generation=? AND real_planets=0 AND planets>0 LIMIT 1",String.class,info.version());
        var two=options("extra","planet",false,host);World a=pop.draw(two),b=pop.draw(two);
        assertEquals(a.bodies(),b.bodies());assertNotEquals(a.salt(),b.salt());
        var solar=options("solar","moon",true,null);World known=pop.draw(solar);assertEquals(29,known.bodies().size());
        assertEquals(new Ellipsoid(13,11.4,9.1),known.body("phobos").shape());
        assertEquals(new Ellipsoid(71492,71492,66854),known.body("jupiter").shape());
        assertTrue(known.bodies().stream().filter(q->!q.star()).allMatch(q->q.shape()!=null));
        for(var body:a.bodies())if(!body.star()){
            assertNotNull(body.shape());
            double f=1-body.shape().cKm()/body.shape().aKm();
            assertTrue(f>0 && f<=("moon".equals(body.kind())?.02:.03));
            assertEquals(body.radiusKm(),body.shape().volumeRadius(),1e-9);
        }
        assertTrue(known.station().real());assertEquals("moon",known.station().kind());
        var px=options("extra","planet",true,"5853498713190525696");World prox=pop.draw(px);
        assertEquals(2,prox.bodies().stream().filter(q->q.kind().equals("planet")).count());
        assertTrue(prox.bodies().stream().filter(q->!q.star()).allMatch(q->q.shape().spherical()));
        assertTrue(prox.bodies().stream().filter(Body::star).count()>=3);
        assertThrows(ResponseStatusException.class,()->pop.draw(options("extra","moon",true,null)));
        var saved=store.save(a);
        var settings=new Population.Rules("test-repeatable",2,3,1,1.8,.05,.4,.1,.5,30,.5,2);
        assertNoGeneratedStars(pop.regenerate(settings).version());World changed=pop.draw(two);assertNotEquals(a.bodies(),changed.bodies());
        assertEquals(known.bodies(),pop.draw(solar).bodies());assertEquals(prox.bodies(),pop.draw(px).bodies());
        assertEquals(a.bodies(),store.owner(saved.ownerKey()).bodies());
        pop.regenerate(settings);assertEquals(changed.bodies(),pop.draw(two).bodies());
    }
}
