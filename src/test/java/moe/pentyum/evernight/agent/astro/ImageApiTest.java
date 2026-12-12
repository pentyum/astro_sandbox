package moe.pentyum.evernight.agent.astro;

import java.util.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named="ASTRO_DB_TESTS",matches="1")
@Transactional
class ImageApiTest {
    @Autowired JdbcTemplate db;
    @Autowired Accounts accounts;
    @Autowired AgentListener permissions;
    @Autowired Environment env;
    @Autowired RunJournal journal;
    @Autowired AgentRunApi agent;
    @Autowired ImageApi images;
    @Autowired ReplayVideo videos;
    @Autowired WorldStore worlds;
    @Autowired Population population;
    @Autowired Sky sky;
    @Autowired JsonMapper json;

    @Test void lunarPhotocentreIsDisplacedTowardsTheSunThroughTheRealExposurePath()throws Exception{
        var options=json.readValue("""
                {"observationMode":"image","area":"solar","target":"planet","realOnly":true,
                "allowDaylightObservation":true,"seeingEnabled":false,"photometricNoise":false,"astrometricNoise":false}
                """,GameOptions.class);
        var solar=population.draw(options);
        var earth=new SystemModel.World(solar.salt(),solar.hostKey(),solar.title(),"earth",true,solar.backgroundExclusions(),solar.bodies());
        int lon=0;
        while(lon<360 && sky.locate(sky.context(earth,0,0,lon),"body:moon").alt_deg()<35)lon+=30;
        assertTrue(lon<360);
        var c=sky.context(earth,0,0,lon);
        var moon=sky.locate(c,"body:moon");
        double az=moon.az_deg(),alt=moon.alt_deg();
        var game=new ObservationWorld.Game(earth,ObservationRules.startingAt(options,0,lon));
        var pointing=new Exposure.Pointing(az,alt,1,null,2d);
        var band=CatalogDetector.Band.G;
        var camera=ImageDetector.Camera.of(pointing,band,0,1,1,null,false,1,1);
        var image=new ImageDetector(camera,0,new SplittableRandom(1));
        Exposure.integrate(sky,game,0,new ObservationWorld.Coordinates(0,lon),1,pointing,band,camera.sourceDepth(),image);
        var product=image.finish();
        var plane=Sky.square(c.site(),az,alt,2);
        var sun=c.stellarLight().get("primary").dir();
        var data=java.nio.ByteBuffer.wrap(product.fits());
        data.position(2880);
        double total=0,x=0,y=0;
        for(int j=0;j<2048;j++)for(int i=0;i<2048;i++){
            double f=data.getFloat();
            total+=f;x+=f*(i-1023.5);y+=f*(j-1023.5);
        }
        assertEquals(0,product.info().saturatedPixels());
        assertEquals(moon.mag_g(),Bands.mag(total/camera.zeroJy()),.005);
        assertTrue((x*sun.dot(plane.right())+y*sun.dot(plane.up()))/total>20);
        String dir=System.getenv("ASTRO_PHASE_DIR");
        if(dir!=null){
            Files.createDirectories(Path.of(dir));
            Files.write(Path.of(dir,"lunar-exposure.fits"),product.fits());
        }
    }

    @Test void fitsIsPrivateAtomicAndStableAcrossRetryAndReplay(@org.junit.jupiter.api.io.TempDir Path dir)throws Exception{
        var api=MockMvcBuilders.standaloneSetup(agent,images).setControllerAdvice(new ApiErrors())
                .addFilters(permissions.isolateAgent(env,journal)).build();
        var options=json.readValue("""
                {"observationMode":"image","area":"solar","target":"planet","realOnly":true,
                "allowDaylightObservation":true,"seeingEnabled":false,"revealStartCoordinates":false}
                """,GameOptions.class);
        var solar=population.draw(options);
        var mars=new SystemModel.World(solar.salt(),solar.hostKey(),solar.title(),"mars",true,solar.backgroundExclusions(),solar.bodies());
        var room=worlds.open(mars,ObservationRules.startingAt(options,0,0),1);
        var key=accounts.createKey(1,"image");
        String auth="Bearer "+accounts.secret(1,key.id());
        String run=(String)journal.register(worlds.room(room.gameId(),false).owner(),accounts.agent(auth),
                "192.0.2.1",new RunJournal.Registration("image","test","test")).get("runId");
        var headers=new HttpHeaders();
        headers.set("Authorization",auth);headers.set("X-Astro-Run",run);
        assertTrue(journal.gameForRun(run).rule().imaging());
        var star=sky.at(mars,0,0,0,0,0,180,6).sources().stream()
                .filter(s->s.mag_g()>0 && s.mag_g()<3 && s.alt_deg()>20 && s.angular_diameter_arcsec()<1)
                .findFirst().orElseThrow();
        var input=json.createObjectNode().put("type","observation").put("thought","测光").put("reason","验证")
                .put("az",star.az_deg()).put("alt",star.alt_deg()).put("exposureSeconds",60);
        String endpoint="/api/agent/steps";
        api.perform(post(endpoint).headers(headers).contentType("application/json")
                .content(json.writeValueAsBytes(input.put("mag",4)))).andExpect(status().isUnprocessableEntity());
        input.remove("mag");
        String digest=null;
        for(int i=0;i<2;i++){
            var response=api.perform(post(endpoint).headers(headers).header("Idempotency-Key","frame-1")
                    .contentType("application/json").content(json.writeValueAsBytes(input)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.step").value(1))
                    .andExpect(jsonPath("$.observation.image.width").value(2048))
                    .andExpect(jsonPath("$.observation.fieldWidthDeg").value(2.0))
                    .andExpect(jsonPath("$.observation.station_lat_deg").doesNotExist())
                    .andExpect(jsonPath("$.observation.count").doesNotHaveJsonPath())
                    .andExpect(jsonPath("$.observation.sources").doesNotHaveJsonPath())
                    .andReturn().getResponse();
            String sha=json.readTree(response.getContentAsByteArray()).at("/observation/image/sha256").asString();
            if(i==0)digest=sha;
            assertEquals(digest,sha);
        }
        assertEquals(60,journal.cost(run).seconds().doubleValue());
        var manifest=dir.resolve("replay.json");
        videos.writeManifest(run,manifest);
        var steps=json.readTree(manifest.toFile()).path("steps");
        assertEquals(1,steps.size());
        var image=steps.get(0).path("image");
        assertEquals(2048,image.path("size").asInt());
        assertTrue(image.path("whiteJy").asDouble()>image.path("blackJy").asDouble());
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM observatory_step WHERE run_id=?",Integer.class,run));
        api.perform(get("/api/agent/catalog").headers(headers)).andExpect(status().isUnprocessableEntity());
        api.perform(get("/api/agent/observation").headers(headers)).andExpect(jsonPath("$.image.sha256").value(digest));
        String live="/api/watch/runs/"+run+"/images/1",archive="/api/archives/"+run+"/steps/1/image";
        api.perform(get(live)).andExpect(status().isUnauthorized());
        api.perform(get(archive)).andExpect(status().isUnauthorized());
        var req=new MockHttpServletRequest();
        Accounts.signIn(req,new Accounts.User(1,"admin",true));
        var session=(MockHttpSession)req.getSession();
        for(String url:List.of("/api/agent/image","/api/agent/image?step=1",live,archive)){
            var request=get(url);
            if(url.startsWith("/api/agent"))request.headers(headers);else request.session(session);
            var response=api.perform(request).andExpect(status().isOk()).andExpect(header().string("X-Image-SHA256",digest))
                    .andExpect(content().contentType("application/fits")).andReturn().getResponse();
            byte[] data=response.getContentAsByteArray();
            assertEquals(digest,HexFormat.of().formatHex(Digests.hash(data)));
            assertEquals(data.length,response.getContentLength());
            if(url.equals(archive))
                assertArrayEquals(ReplayImage.from(journal.latest(run).image(),data).png(),image.path("png").binaryValue());
            if(url.equals(archive)&&System.getenv("ASTRO_TEST_FITS")!=null)
                Files.write(Path.of(System.getenv("ASTRO_TEST_FITS")),data);
        }
        headers.set("Authorization","Bearer "+accounts.secret(1,accounts.createKey(1,"other").id()));
        api.perform(get("/api/agent/image").headers(headers)).andExpect(status().isNotFound());
    }
}
