package moe.pentyum.evernight.agent.astro;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named="ASTRO_DB_TESTS",matches="1")
@Transactional
class RunJournalTest {
    @Autowired RunArchives archives;
    private static final String REG_IP="192.0.2.41", STEP_IP="2001:db8::5";
    @Autowired RunJournal journal;
    @Autowired JournalApi journalApi;
    @Autowired AgentRunApi agentApi;
    @Autowired Sky sky;
    @Autowired WorldStore worlds;
    @Autowired Population population;
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;
    @Autowired tools.jackson.databind.json.JsonMapper json;
    @Autowired ReplayVideo videos;
    @Autowired ReplayFiles files;
    @Autowired org.springframework.boot.info.BuildProperties build;

    @Autowired Accounts accounts;
    private String testBearer;
    private java.util.Map<String,Object> register(String invitation,String ip,RunJournal.Registration registration){
        if(testBearer==null){
            var key=accounts.createKey(1,"测试");
            testBearer="Bearer "+accounts.secret(1,key.id());
        }
        return journal.register(worlds.inviteOwner(RunJournal.bearer(invitation)),accounts.agent(testBearer),ip,registration);
    }
    @Test void manifestKeepsTheOpeningVersionWhenRenderedWithANewerBuild(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        var invite=invitation();
        byte[] owner=worlds.inviteOwner(invite.substring(7));
        assertEquals(build.getVersion(),worlds.runWorld(owner).gameVersion());
        var joined=register(invite,REG_IP,new RunJournal.Registration("巡天","HTTP","test"));
        String id=(String)joined.get("runId");
        journal.submit((String)joined.get("runId"),STEP_IP,null,statement("final","完成"));
        db.update("UPDATE observatory_world SET settings=JSON_SET(settings,'$.gameVersion','0.9.0') WHERE owner_hash=?",owner);
        var file=temp.resolve("replay.json");
        videos.writeManifest(id,file);
        var manifest=json.readTree(file.toFile());
        assertEquals("0.9.0",manifest.get("gameVersion").asString());
        assertEquals(json.valueToTree(worlds.runWorld(owner).rule()),manifest.get("stationRule"));
        assertEquals(manifest.get("speechCacheIdentities").get("observer"),manifest.get("speechCacheIdentities").get("narrator"));
        assertEquals(build.getVersion(),manifest.get("renderVersion").asString());
        assertEquals(json.valueToTree(ReplayVideo.Settings.DEFAULT),manifest.get("settings"));
        db.update("UPDATE observatory_world SET settings=JSON_REMOVE(settings,'$.gameVersion') WHERE owner_hash=?",owner);
        videos.writeManifest(id,file);
        assertTrue(json.readTree(file.toFile()).get("gameVersion").isNull());
        var movie=files.movie(id);
        var hasVideo=(java.util.function.BooleanSupplier)()->{
            var matches=(List<?>)archives.list("all",id,0,1L).get("items");
            return Boolean.TRUE.equals(((Map<?,?>)matches.getFirst()).get("hasVideo"));
        };
        assertFalse(hasVideo.getAsBoolean());
        videos.queue(id,false,null);
        db.update("UPDATE observatory_video SET state='ready' WHERE run_id=?",id);
        assertEquals("ready",videos.queue(id,false,null).status());
        var settings=new ReplayVideo.Settings(1.25,15,0.5);
        var queued=videos.queue(id,true,settings);
        assertEquals("queued",queued.status());
        assertEquals(settings,queued.settings());
        assertEquals(settings,videos.queue(id,true,ReplayVideo.Settings.DEFAULT).settings());
        db.update("UPDATE observatory_video SET state='rendering' WHERE run_id=?",id);
        assertEquals(settings,videos.queue(id,true,ReplayVideo.Settings.DEFAULT).settings());
        videos.writeManifest(id,file);
        assertEquals(json.valueToTree(settings),json.readTree(file.toFile()).get("settings"));
        db.update("UPDATE observatory_video SET state='failed' WHERE run_id=?",id);
        var retried=videos.queue(id,false,null);
        assertEquals(settings,retried.settings());
        db.update("UPDATE observatory_video SET state='rendering',bytes=2048 WHERE task_id=?",retried.taskId());
        assertFalse(hasVideo.getAsBoolean());
        java.nio.file.Files.write(movie,new byte[2048]);
        assertTrue(hasVideo.getAsBoolean());
        videos.cancel(UUID.fromString(retried.taskId()),new Accounts.User(1,"admin",true));
        assertEquals("cancelling",videos.queue(id,true,null).status());
        assertEquals(2048,videos.status(id).bytes());
        assertTrue(hasVideo.getAsBoolean());
        java.nio.file.Files.delete(movie);
        assertFalse(hasVideo.getAsBoolean());
        assertThrows(ResponseStatusException.class,()->videos.queue(id,true,new ReplayVideo.Settings(4,20,0.85)));
        assertThrows(ResponseStatusException.class,()->videos.queue(id,true,new ReplayVideo.Settings(1,24,0.85)));
        assertThrows(ResponseStatusException.class,()->videos.queue(id,true,new ReplayVideo.Settings(1,20,-2)));
    }

    @Test void twoRunsShareOpeningSkyAndMovingOneDoesNotMoveTheOther(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var world=population.draw(new WorldFactory.Options("solar","planet",true,null,null,null,null,false,true));
        var rule=new WorldStore.StationRule(WorldStore.Movement.surface,-33.16,-83.343,true,false,true);
        var invite="Bearer "+worlds.save(world,rule).agentKey();
        String moved=(String)register(invite,REG_IP,new RunJournal.Registration("甲","HTTP","DeepSeek-flash")).get("runId");
        String stayed=(String)register(invite,REG_IP,new RunJournal.Registration("乙","HTTP","test")).get("runId");
        var move=new WorldStore.SurfaceMove(0d,world.station().radiusKm()*Math.toRadians(156));
        for(var id:List.of(moved,stayed))
            journal.submit(id,STEP_IP,null,new RunJournal.Action("observation","观测","检验站点",null,0d,null,null,
                    0d,30d,5d,2d,null,id.equals(moved)?move:null,CatalogDetector.Band.G,new java.math.BigDecimal("0.001")));
        var path=dir.resolve("move.json");
        videos.writeManifest(moved,path);var a=json.readTree(path.toFile());
        videos.writeManifest(stayed,path);var b=json.readTree(path.toFile());
        assertEquals("default:deepseek-flash",a.get("observerPortraitRef").asString());
        assertTrue(a.get("observerPortrait").asString().length()>100);
        assertFalse(b.has("observerPortrait"));
        assertEquals(a.get("openingSky"),b.get("openingSky"));
        var opening=a.get("openingSky");
        assertEquals(0,opening.get("t").asDouble());
        assertEquals(rule.lat(),opening.at("/site/lat").asDouble());
        assertEquals(rule.lon(),opening.at("/site/lon").asDouble());
        assertTrue(opening.get("sources").values().stream().anyMatch(row ->
                row.get(0).asString().startsWith("star:") && row.size()==8 && !row.get(7).asString().isBlank()));
        assertTrue(opening.get("sources").values().stream().allMatch(row -> row.size()==7 || row.get(3).asDouble()<=2.5));
        var first=a.at("/steps/0");var samples=first.at("/journey/samples");
        assertTrue(samples.size()>2);
        assertEquals(opening,samples.get(0).get("sky"));
        var expected=move.destination(new WorldStore.Coordinates(rule.lat(),rule.lon()),world.station().surface());
        assertEquals(expected.lat(),first.get("lat").asDouble(),1e-7);
        assertEquals(96.657,first.get("lon").asDouble(),1e-7);
        assertEquals(first.get("lat"),samples.get(samples.size()-1).at("/sky/site/lat"));
        assertEquals(1,a.get("steps").size());
        var other=b.at("/steps/0");
        assertFalse(other.has("journey"));
        assertEquals(rule.lat(),other.get("lat").asDouble());assertEquals(rule.lon(),other.get("lon").asDouble());
        assertNull(journal.savedReply(stayed,1).observation().station_lat_deg());
    }

    private String invitation() {return invitation(false);}
    private String invitation(boolean timeForwardOnly) {
        var settings=new WorldFactory.Options("solar","planet",true,null,null,null,null,false,timeForwardOnly);
        return "Bearer "+worlds.save(population.draw(settings),new WorldStore.StationRule(WorldStore.Movement.fixed,30,10,timeForwardOnly,true,true)).agentKey();
    }
    private static RunJournal.Action observation(String reason,Double t,Double lon) {
        return new RunJournal.Action("observation","检验运动",reason,null,t,null,lon,null,null,180d,3d,null);
    }
    private static RunJournal.Action statement(String kind,String text) {
        return new RunJournal.Action(kind,null,null,text,null,null,null,null,null,null,null,null);
    }
    @Test void exposureBenchmarkCountsAcceptedShutterTimeForEachRunExactlyOnce() throws Exception {
        var reg=new RunJournal.Registration("巡天","test","test");
        var invite=invitation();
        var a=register(invite,REG_IP,reg);String key=(String)a.get("runId"),id=(String)a.get("runId");
        var b=register(invite,REG_IP,reg);String other=(String)b.get("runId");
        String template="""
                {"type":"observation","thought":"计时","reason":"曝光测试","mag":-30,"radius":0.01,"exposureSeconds":%s}
                """;
        var first=json.readValue(template.formatted("0.125"),RunJournal.Action.class);
        var second=json.readValue(template.formatted("0.250"),RunJournal.Action.class);
        var api=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(agentApi).build();
        api.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/agent/steps")
                .header("Authorization",testBearer).header("X-Astro-Run",id).header("Idempotency-Key","one").contentType("application/json")
                .content(template.formatted("0.125")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.totalExposureSeconds").value(.125))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.observation.exposureSeconds").value(.125));
        var accepted=journal.submit(key,STEP_IP,"one",first);
        assertEquals(0,accepted.observation().count());
        assertEquals(.125,accepted.totalExposureSeconds().doubleValue());
        assertEquals(accepted,journal.submit(key,STEP_IP,"one",first));
        assertThrows(ResponseStatusException.class,()->journal.submit(key,STEP_IP,"one",second));
        for(String invalid:List.of("-1","0","0.0001","3600.001"))
            assertThrows(ResponseStatusException.class,()->journal.submit(key,STEP_IP,"bad",
                    json.readValue(template.formatted(invalid),RunJournal.Action.class)));
        var rejected=json.readValue("{\"type\":\"note\",\"text\":\"笔记\",\"exposureSeconds\":1}",RunJournal.Action.class);
        assertThrows(ResponseStatusException.class,()->journal.submit(key,STEP_IP,null,rejected));
        assertEquals(1,journal.submit(other,STEP_IP,"one",second).observation().round());
        assertEquals(2,journal.submit(key,STEP_IP,"two",second).observation().round());
        assertEquals(.375,journal.submit(key,STEP_IP,null,statement("final","完成")).totalExposureSeconds().doubleValue());
        assertEquals(.375,((Number)journal.status(key).get("totalExposureSeconds")).doubleValue());
        assertEquals(.25,((Number)journal.status(other).get("totalExposureSeconds")).doubleValue());
        assertEquals(.375,journal.agentTimeline(id,3).totalExposureSeconds().doubleValue());
        assertEquals(.375,((Number)archives.archive(id).get("totalExposureSeconds")).doubleValue());
        db.update("UPDATE observatory_step SET event=JSON_REMOVE(event,'$.exposureSeconds') WHERE run_id=? AND step_no=1",id);
        assertEquals(1,journal.agentTimeline(id,0).unmeteredObservations());
        assertEquals(.25,journal.agentTimeline(id,0).totalExposureSeconds().doubleValue());
    }

    @Test void forwardOnlyBenchmarkUsesEachRunsLastAcceptedShutterStart(){
        String invite=invitation(true);
        var registration=new RunJournal.Registration("跨度测试","test","test");
        var a=register(invite,REG_IP,registration);
        var b=register(invite,REG_IP,registration);
        String token=(String)a.get("runId"),id=(String)a.get("runId");
        assertEquals(0d,a.get("elapsedObservationSeconds"));
        var first=observation("首次观测",900.25,null);
        var later=observation("复测",2400.5,null);
        assertEquals(900.25,journal.submit(token,STEP_IP,"first",first).elapsedObservationSeconds());
        assertEquals(900.25,journal.submit(token,STEP_IP,"same",first).elapsedObservationSeconds());
        assertEquals(2400.5,journal.submit(token,STEP_IP,"later",later).elapsedObservationSeconds());
        assertThrows(ResponseStatusException.class,()->journal.submit(token,STEP_IP,"past",first));
        assertEquals(900.25,journal.submit(token,STEP_IP,"first",first).elapsedObservationSeconds());
        assertEquals(2400.5,journal.submit(token,STEP_IP,"note",statement("note","记录")).elapsedObservationSeconds());
        assertEquals(2400.5,journal.submit(token,STEP_IP,"final",statement("final","完成")).elapsedObservationSeconds());
        assertEquals(2400.5,journal.status(token).get("elapsedObservationSeconds"));
        assertEquals(2400.5,archives.archive(id).get("elapsedObservationSeconds"));
        assertEquals(2400.5,journal.agentTimeline(id,3).elapsedObservationSeconds());
        assertEquals(0d,journal.status((String)b.get("runId")).get("elapsedObservationSeconds"));
        assertNull(register(invitation(false),REG_IP,registration).get("elapsedObservationSeconds"));
    }

    @Test void johnsonVIsTheOnlyReportedBandAndMissingPhotometryDoesNotBecomeAReading(){
        var landing=population.search("solar","planet",true,"mars").items().getFirst().id();
        var opt=json.createObjectNode().put("area","solar").put("target","planet").put("allowDaylightObservation",true);
        opt.set("landing",json.valueToTree(landing));
        var world=population.draw(json.treeToValue(opt,WorldFactory.Options.class));
        assertEquals(Bands.SUN_V,world.body("primary").absV());
        var invite=worlds.save(world,new WorldStore.StationRule(WorldStore.Movement.fixed,30,120,false,true,true));
        var reg=register("Bearer "+invite.agentKey(),REG_IP,new RunJournal.Registration("V","test","model"));
        String token=(String)reg.get("runId");
        var action=json.readValue("{\"type\":\"observation\",\"thought\":\"test\",\"reason\":\"V only\",\"band\":\"V\",\"exposureSeconds\":60}",RunJournal.Action.class);
        var reply=journal.submit(token,STEP_IP,"V",action);
        assertEquals(CatalogDetector.Band.V,reply.observation().band());
        assertEquals(reply,journal.submit(token,STEP_IP,"V",action));
        boolean redetected=false,missing=false;
        for(var truth:archives.frame((String)reg.get("runId"),1)){
            if(truth.number()==null){
                if(truth.ref().startsWith("star:") && truth.details().mag_v()==null)missing=true;
                continue;
            }
            var row=reply.observation().sources().get(truth.number().ordinal()-1);
            assertNull(row.mag_g());assertNull(row.mag_bp());assertNull(row.mag_rp());
            assertEquals(truth.details().mag_v(),row.mag_v());assertTrue(row.mag_v()<=6);
            if(truth.mag()>6)redetected=true;
        }
        assertTrue(missing);assertTrue(redetected);
        assertEquals(reply,journal.savedReply((String)reg.get("runId"),1));
    }

    @Test void singleBandDetectionUsesMeasuredFluxAndIsSavedOncePerObservation(){
        var options=json.readValue("""
                {"area":"solar","target":"planet","photometricNoise":true,"astrometricNoise":false,"seeingEnabled":false,"fluxNoisePercent":2.5,"allowDaylightObservation":true}
                """,WorldFactory.Options.class);
        var keys=worlds.save(population.draw(options),ObservationRules.startingAt(options,20,10));
        var registered=register("Bearer "+keys.agentKey(),REG_IP,new RunJournal.Registration("测光","test","test"));
        var rule=(WorldStore.AgentRule)registered.get("stationRule");
        assertTrue(rule.photometricNoise());assertEquals(2.5,rule.fluxNoisePercent());
        String id=(String)registered.get("runId"),token=(String)registered.get("runId");
        var request=new RunJournal.Action("observation","测颜色","同站同刻复测",null,0d,null,null,null,null,180d,8d,null,null,CatalogDetector.Band.RP);
        var first=journal.submit(token,STEP_IP,"first",request);
        var second=journal.submit(token,STEP_IP,"second",request);
        assertEquals(first,journal.submit(token,STEP_IP,"first",request));
        assertEquals(first,journal.savedReply(id,1));
        assertEquals(second.observation(),journal.latest(token));
        for(String invalid:List.of("[\"G\",\"RP\"]","1","\"G,RP\""))
            assertThrows(tools.jackson.core.JacksonException.class,
                    ()->json.readValue("{\"band\":"+invalid+"}",RunJournal.Action.class));
        var measured=first.observation().sources();
        assertEquals(CatalogDetector.Band.RP,first.observation().band());
        assertEquals(CatalogDetector.Band.RP,journal.agentTimeline(id,0).steps().getFirst().band());
        assertEquals(4.94065,rule.limitingMag(),1e-5);
        boolean scatteredIn=false,red=false;
        for(var truth:archives.frame(id,1)){
            if(truth.number()==null)continue;
            var row=measured.get(truth.number().ordinal()-1);
            assertEquals(truth.az(),row.az_deg());assertEquals(truth.alt(),row.alt_deg());
            assertEquals(truth.details().radial_velocity_kms(),row.radial_velocity_kms());
            assertNull(row.mag_g());assertNull(row.mag_bp());
            assertTrue(row.mag_rp()<=rule.limitingMag());
            scatteredIn|=truth.details().mag_rp()>rule.limitingMag();
            red|=truth.mag()>6;
        }
        assertTrue(scatteredIn);assertTrue(red);
        var secondPositions=new HashSet<Double>();
        for(var s:second.observation().sources())secondPositions.add(s.az_deg());
        assertTrue(measured.stream().anyMatch(s->!secondPositions.contains(s.az_deg())));
        assertThrows(ResponseStatusException.class,()->journal.submit(token,STEP_IP,"first",observation("改用 G 波段",0d,null)));
        db.update("UPDATE observatory_world SET settings=JSON_REMOVE(settings,'$.stationRule.photometricNoise','$.stationRule.fluxNoisePercent') WHERE owner_hash=?",worlds.inviteOwner(keys.agentKey()));
        var old=(WorldStore.AgentRule)journal.status(token).get("stationRule");
        assertFalse(old.photometricNoise());assertEquals(1,old.fluxNoisePercent());
    }
    @Test void multilineTextSurvivesJsonSubmissionAndBothReplayViews() {
        var run=register(invitation(),REG_IP,new RunJournal.Registration("巡天","astro.py","model"));
        String id=(String)run.get("runId"),token=(String)run.get("runId");
        String thought="测量方位变化。\n\n比较两个时刻。", reason="第一行。\n第二行。";
        var fields=Map.of("type","observation","thought",thought,"reason",reason);
        var observation=json.readValue(json.writeValueAsString(fields),RunJournal.Action.class);
        var result=journal.submit(token,STEP_IP,"observe-file",observation);
        assertFalse(result.observation().sources().isEmpty());
        String text="记录上一份星表。\n\n再次测量 #1.1。";
        var note=json.readValue(json.writeValueAsString(Map.of("type","note","text",text)),RunJournal.Action.class);
        journal.submit(token,STEP_IP,"note-file",note);
        var blind=journal.agentTimeline(id,0).steps();
        assertEquals(thought,blind.get(0).thought());assertEquals(reason,blind.get(0).reason());
        assertEquals(text,blind.get(1).text());
        assertEquals(List.of(new RunJournal.Citation(1,new CatalogNumber(1,1))),blind.get(1).references());
        var truth=archives.godView(id).events();
        assertEquals(thought,truth.get(0).thought());assertEquals(text,truth.get(1).text());
    }

    @Test void classicRulesAndObservationsUseTheSeeingSavedAtOpening(){
        var mars=population.search("solar","planet",true,"mars").items().getFirst().id();
        var input=json.createObjectNode().put("gameMode","classic").put("allowDaylightObservation",true)
                .put("revealLandingScope",false);
        input.set("landing",json.valueToTree(mars));
        var opts=json.treeToValue(input,WorldFactory.Options.class);
        var w=population.draw(opts);
        var rule=ObservationRules.startingAt(opts,0,0);
        assertEquals("classic",rule.gameMode());
        assertTrue(rule.astrometricNoise());assertNull(rule.management());
        var keys=worlds.save(w,rule);
        var joined=register("Bearer "+keys.agentKey(),REG_IP,new RunJournal.Registration("巡天","qa","qa"));
        String id=(String)joined.get("runId");
        var book=(AgentRulebook.Page)joined.get("rulebook");
        assertTrue(book.topics().containsKey("seeing"));assertFalse(book.topics().containsKey("operations"));
        assertFalse(book.toString().contains("mars"));assertFalse(book.toString().contains("太阳系"));
        var obs=observation("对照",0d,null);
        var first=journal.submit(id,STEP_IP,"known",obs);
        assertTrue(first.observation().seeingArcsec()>0);
        assertEquals(Seeing.widthFactor(first.observation().seeingArcsec(),1),first.observation().positionSigmaArcsec(),1e-10);
        assertNull(first.charge());assertFalse(journal.status(id).containsKey("operations"));
        var row=first.observation().sources().getFirst();
        var truth=Arrays.stream(archives.frame(id,1)).filter(s->row.number().equals(s.number())).findFirst().orElseThrow();
        assertTrue(row.alt_deg()!=truth.alt()||row.az_deg()!=truth.az());
        assertEquals(first,journal.submit(id,STEP_IP,"known",obs));
        assertEquals(first.observation(),journal.latest(id));
        assertThrows(ResponseStatusException.class,()->journal.submit(id,STEP_IP,null,json.readValue(
                "{\"type\":\"observation\",\"thought\":\"a\",\"reason\":\"b\",\"siteId\":1}",RunJournal.Action.class)));
        db.update("UPDATE observatory_world SET settings=JSON_REMOVE(settings,'$.stationRule.astrometricNoise','$.stationRule.astrometrySigmaArcsec','$.stationRule.management','$.stationRule.gameMode','$.stationRule.seeing') WHERE owner_hash=?",
                worlds.inviteOwner(keys.agentKey()));
        var legacy=(WorldStore.AgentRule)journal.status(id).get("stationRule");
        assertEquals("classic",legacy.gameMode());assertFalse(legacy.astrometricNoise());assertNull(legacy.seeing());
        assertFalse(AgentRulebook.read(legacy,"overview").topics().containsKey("seeing"));
        assertNull(journal.submit(id,STEP_IP,null,obs).observation().seeingArcsec());
    }

    @Test void aNewRoomFromAnOlderManagementGameUsesFixedRulesWithoutChangingTheArchive(){
        var opts=json.readValue("{\"area\":\"solar\",\"target\":\"planet\",\"gameMode\":\"management\"}",WorldFactory.Options.class);
        var room=worlds.open(population.draw(opts),ObservationRules.startingAt(opts,28,105));
        var owner=worlds.inviteOwner(room.keys().agentKey());
        db.update("UPDATE observatory_world SET settings=JSON_SET(settings,'$.stationRule.movementMode','coordinates','$.stationRule.revealStartCoordinates',CAST('true' AS JSON)) WHERE owner_hash=?",owner);
        var historical=worlds.runWorld(owner);
        assertEquals(WorldStore.Movement.coordinates,historical.rule().movementMode());
        assertEquals(28d,historical.rule().forAgent().lat());
        var copy=worlds.open(historical.world(),historical.rule());
        assertEquals(WorldStore.Movement.surface,copy.stationRule().movementMode());
        assertNull(copy.stationRule().forAgent().lat());
        assertEquals(historical.rule(),worlds.runWorld(owner).rule());
    }

    @Test void portableApertureDistinguishesNewCustomAndHistoricalManagementGames(){
        var input=json.createObjectNode().put("area","solar").put("target","moon").put("gameMode","management");
        var config=(tools.jackson.databind.node.ObjectNode)json.valueToTree(ObservatoryBusiness.DEFAULT);
        input.set("management",config);
        config.remove("surveyApertureMm");
        var options=json.treeToValue(input,WorldFactory.Options.class);
        assertEquals(50d,options.management().surveyApertureMm());
        config.put("surveyApertureMm",65);
        options=json.treeToValue(input,WorldFactory.Options.class);
        var room=worlds.open(population.draw(options),ObservationRules.startingAt(options,0,0));
        var owner=worlds.inviteOwner(room.keys().agentKey());
        var stored=worlds.runWorld(owner).rule();
        var survey=json.readValue("{\"type\":\"observation\"}",RunJournal.Action.class);
        var state=ObservatoryBusiness.State.initial(stored);
        assertEquals(.4225,ObservatoryBusiness.plan(stored,state,java.math.BigDecimal.ZERO,StepKind.OBSERVATION,survey,1,Ellipsoid.sphere(6371),null).lightFactor(),1e-12);
        assertEquals(65d,stored.forAgent().management().surveyApertureMm());
        db.update("UPDATE observatory_world SET settings=JSON_REMOVE(settings,'$.stationRule.management.surveyApertureMm') WHERE owner_hash=?",owner);
        var old=worlds.runWorld(owner).rule();
        assertEquals(100d,old.forAgent().management().surveyApertureMm());
        assertEquals(1,ObservatoryBusiness.plan(old,state,java.math.BigDecimal.ZERO,StepKind.OBSERVATION,survey,1,Ellipsoid.sphere(6371),null).lightFactor());
    }

    @Test void managementAccountsForParallelSitesAndRollsBackRejectedOperations(){
        var opts=json.readValue("""
            {"area":"solar","target":"planet","realOnly":true,"gameMode":"management","allowDaylightObservation":true,
             "timeForwardOnly":false,"photometricNoise":false,"seeingLogScatter":0,"fluxNoisePercent":0.01,"revealStartCoordinates":true,"movementMode":"coordinates"}
            """,WorldFactory.Options.class);
        var solar=population.draw(opts);
        var mars=new SystemModel.World(solar.salt(),solar.hostKey(),solar.title(),"mars",true,solar.backgroundExclusions(),solar.bodies());
        double sun=sky.locate(sky.context(mars,0,0,0),"body:primary").alt_deg();
        double night=sun>0?180:0;
        var rule=ObservationRules.startingAt(opts,0,night);
        assertTrue(rule.timeForwardOnly());assertFalse(rule.allowDaylightObservation());
        assertEquals(WorldStore.Movement.surface,rule.movementMode());assertFalse(rule.revealStartCoordinates());
        var keys=worlds.save(mars,rule);
        var agent=new RunJournal.Registration("经营","qa","qa");
        var registered=register("Bearer "+keys.agentKey(),REG_IP,agent);
        String id=(String)registered.get("runId");
        var publicRule=(WorldStore.AgentRule)registered.get("stationRule");
        assertNull(publicRule.lat());assertNull(publicRule.lon());
        var other=register("Bearer "+keys.agentKey(),REG_IP,agent);
        java.util.function.Function<String,RunJournal.Action> action=fields->{
            var node=(tools.jackson.databind.node.ObjectNode)json.readTree("{"+fields+"}");
            node.put("thought","测量");
            if(!node.has("reason"))node.put("reason","比较台址");
            return json.treeToValue(node,RunJournal.Action.class);
        };
        var build=action.apply("\"type\":\" build_site \",\"telescope\":\"standard\"");
        var scout=action.apply("\"type\":\"observation\",\"t\":0");
        assertThrows(ResponseStatusException.class,()->journal.submit(id,STEP_IP,null,build));
        assertThrows(ResponseStatusException.class,()->journal.submit(id,STEP_IP,null,action.apply("\"type\":\"observation\",\"exposureSeconds\":6")));
        assertThrows(ResponseStatusException.class,()->journal.submit(id,STEP_IP,null,action.apply("\"type\":\"observation\",\"band\":\"BP\"")));
        var first=journal.submit(id,STEP_IP,"survey",scout);
        assertEquals(0,first.charge().cost().compareTo(java.math.BigDecimal.ONE));
        assertEquals(first,journal.submit(id,STEP_IP,"survey",scout));
        assertNull(first.observation().station_lat_deg());
        assertEquals(1.5,first.observation().seeingArcsec());
        assertEquals(50d,publicRule.management().surveyApertureMm());
        assertEquals(5*Seeing.widthFactor(1.5,.25)*Math.sqrt(60/(5*.25)),first.observation().positionSigmaArcsec(),1e-10);
        var source=first.observation().sources().getFirst();
        assertNull(source.spectral_type());assertNull(source.angular_diameter_arcsec());assertNull(source.radial_velocity_kms());
        var star=Arrays.stream(archives.frame(id,1)).filter(row->source.number().equals(row.number())).findFirst().orElseThrow();
        assertTrue(source.az_deg()!=star.az()||source.alt_deg()!=star.alt());
        var one=journal.submit(id,STEP_IP,"build",build);
        assertEquals(1,one.charge().siteId());assertEquals(one,journal.submit(id,STEP_IP,"build",build));
        assertFalse(json.valueToTree(journal.status(id)).at("/operations/sites/0").has("lat"));
        assertThrows(ResponseStatusException.class,()->journal.submit(id,STEP_IP,null,build));
        var absoluteCoords=action.apply("\"type\":\"observation\",\"lat\":0,\"lon\":"+night);
        assertThrows(ResponseStatusException.class,()->journal.submit(id,STEP_IP,null,absoluteCoords));
        var dayTrip=action.apply("\"type\":\"observation\",\"move\":{\"bearingDeg\":90,\"distanceKm\":"+Math.PI*mars.station().radiusKm()+"}");
        assertTrue(assertThrows(ResponseStatusException.class,()->journal.submit(id,STEP_IP,null,dayTrip)).getReason().contains("亮面"));
        var marsShape=mars.station().surface();
        double oneDegree=SurfaceTrack.directed(marsShape,new WorldStore.Coordinates(0,night),0)
                .arc(Math.atan(marsShape.cKm()/marsShape.aKm()*Math.tan(Math.toRadians(1))));
        String northward="\"type\":\"observation\",\"move\":{\"bearingDeg\":0,\"distanceKm\":"+oneDegree+"}";
        var candidate=journal.submit(id,STEP_IP,null,action.apply(northward));
        assertNull(candidate.observation().station_lat_deg());assertNull(candidate.observation().station_lon_deg());
        journal.submit(id,STEP_IP,null,action.apply(northward+",\"exposureSeconds\":0.125"));
        var selectCandidate=action.apply("\"type\":\"build_site\",\"telescope\":\"standard\",\"surveyStep\":"+candidate.step());
        var built=journal.submit(id,STEP_IP,null,selectCandidate).charge();
        assertEquals(2,built.siteId());assertEquals(candidate.step(),built.surveyStep());
        var hiddenSite=json.valueToTree(journal.status(id)).at("/operations/sites/1");
        assertFalse(hiddenSite.has("lat"));assertFalse(hiddenSite.has("lon"));
        assertThrows(ResponseStatusException.class,()->journal.submit(id,STEP_IP,null,action.apply(
                "\"type\":\"build_site\",\"telescope\":\"wide\",\"surveyStep\":2")));
        String obs="\"type\":\"observation\",\"band\":\"RP\",\"siteId\":";
        var remote=action.apply(obs+"1,\"t\":12,\"reason\":\"复测#1.1\"");
        var measured=journal.submit(id,STEP_IP,null,remote);
        assertEquals(source.az_deg(),measured.observation().az());assertEquals(source.alt_deg(),measured.observation().alt());
        assertEquals(15,measured.observation().radius());
        assertTrue(measured.observation().positionSigmaArcsec()<first.observation().positionSigmaArcsec());
        assertEquals(12,journal.submit(id,STEP_IP,null,action.apply(obs+"2,\"t\":12")).observation().t_seconds());
        var balance=json.valueToTree(journal.status(id)).at("/operations/balance").asDouble();
        for(String invalid:List.of(obs+"1,\"t\":71",obs+"1,\"radius\":16",obs+"9",obs+"1,\"lon\":0",
                "\"type\":\"equip\",\"siteId\":1,\"telescope\":\"deep\",\"t\":60")){
            assertThrows(ResponseStatusException.class,()->journal.submit(id,STEP_IP,null,action.apply(invalid)));
        }
        assertEquals(balance,json.valueToTree(journal.status(id)).at("/operations/balance").asDouble());
        var equip=action.apply("\"type\":\"equip\",\"siteId\":1,\"telescope\":\"deep\",\"t\":72");
        assertEquals("deep",journal.submit(id,STEP_IP,null,equip).charge().telescope());
        assertThrows(ResponseStatusException.class,()->journal.submit(id,STEP_IP,null,action.apply(obs+"1,\"exposureSeconds\":3600")));
        var deep=journal.submit(id,STEP_IP,null,action.apply(obs+"1"));
        assertEquals(3,deep.observation().radius());assertEquals(72,deep.observation().t_seconds());
        var film=(SiteFilm)archives.archive(id).get("siteFilm");
        assertEquals(2,film.sites().size());assertEquals(1,film.sites().get(1).lat(),1e-9);assertEquals(0,film.moments().getFirst().step());
        assertEquals("通用望远镜",film.sites().getFirst().history().getFirst().telescope());
        assertEquals("深场望远镜",film.sites().getFirst().history().getLast().telescope());
        assertEquals(1.5,film.moments().get(one.step()).seeing());
        assertEquals(deep.charge().spent(),film.moments().getLast().spent());
        var light=film.moments().getFirst().lights().getFirst();
        assertEquals(1,light.len(),1e-12);
        assertTrue(light.dot(Vec.polar(night*Vec.RAD,0))<0);
        assertEquals(deep.charge().balance().doubleValue(),json.valueToTree(archives.archive(id)).at("/operations/balance").asDouble());
        assertEquals("exposure",journal.agentTimeline(id,0).steps().getLast().charge().activity());
        assertEquals(10000,json.valueToTree(journal.status((String)other.get("runId"))).at("/operations/balance").asDouble());
    }

    @Test void unlimitedFundingReportsTheGameCatalogueAndCountsSuccessfulCostsOncePerRun(){
        var input=json.createObjectNode().put("area","solar").put("target","planet").put("realOnly",true).put("gameMode","management");
        var config=(tools.jackson.databind.node.ObjectNode)json.valueToTree(ObservatoryBusiness.DEFAULT);
        input.set("management",config);
        config.put("fundingMode","unlimited").remove("budget");
        ((tools.jackson.databind.node.ObjectNode)config.at("/telescopes/0")).put("price",20000);
        var options=json.treeToValue(input,WorldFactory.Options.class);
        var solar=population.draw(options);
        var mars=new SystemModel.World(solar.salt(),solar.hostKey(),solar.title(),"mars",true,solar.backgroundExclusions(),solar.bodies());
        double night=sky.locate(sky.context(mars,0,0,0),"body:primary").alt_deg()>0?180:0;
        var keys=worlds.save(mars,ObservationRules.startingAt(options,0,night));
        var who=new RunJournal.Registration("无限经费","qa","qa");
        var joined=register("Bearer "+keys.agentKey(),REG_IP,who);
        String id=(String)joined.get("runId");
        var other=register("Bearer "+keys.agentKey(),REG_IP,who);
        var management=json.valueToTree(joined).at("/stationRule/management");
        var book=(AgentRulebook.Page)joined.get("rulebook");
        assertTrue(book.topics().containsKey("operations"));
        var equipment=AgentRulebook.read((WorldStore.AgentRule)joined.get("stationRule"),"operations");
        assertTrue(equipment.lines().stream().anyMatch(line->line.contains("wide")&&line.contains("20000")));
        assertEquals("unlimited",management.get("fundingMode").asString());
        assertFalse(management.has("budget"));
        assertEquals(3,management.get("telescopes").size());
        var wide=management.at("/telescopes/0");
        assertEquals("wide",wide.get("id").asString());assertEquals("广域巡天镜",wide.get("name").asString());
        assertEquals(80,wide.get("apertureMm").asDouble());assertEquals(60,wide.get("fieldRadiusDeg").asDouble());
        assertEquals(20000,wide.get("price").asInt());assertEquals(.5,wide.get("perSecond").asDouble());
        var status=json.valueToTree(journal.status(id));
        assertEquals(management,status.at("/stationRule/management"));
        assertFalse(status.get("operations").has("balance"));
        assertEquals(0,status.get("totalSpent").asDouble());
        var survey=json.readValue("""
                {"type":"observation","exposureSeconds":0.125,"thought":"勘测","reason":"选址"}
                """,RunJournal.Action.class);
        var build=json.readValue("""
                {"type":"build_site","telescope":"wide","thought":"建站","reason":"巡天"}
                """,RunJournal.Action.class);
        var first=journal.submit(id,STEP_IP,null,survey);
        assertEquals(0.03,first.totalSpent().doubleValue());
        var built=journal.submit(id,STEP_IP,"purchase",build);
        assertEquals(20500.03,built.totalSpent().doubleValue());assertNull(built.charge().balance());
        assertEquals(built,journal.submit(id,STEP_IP,"purchase",build));
        assertThrows(ResponseStatusException.class,()->journal.submit(id,STEP_IP,null,build));
        assertEquals(built.totalSpent(),journal.submit(id,STEP_IP,null,statement("final","完成")).totalSpent());
        var archive=json.valueToTree(archives.archive(id));
        assertEquals(20500.03,archive.get("totalSpent").asDouble());
        assertEquals(20500.03,archive.at("/operations/spent").asDouble());
        assertFalse(archive.at("/steps/1/charge").has("balance"));
        assertEquals(20500.03,journal.agentTimeline(id,3).totalSpent().doubleValue());
        assertEquals(0,json.valueToTree(journal.status((String)other.get("runId"))).get("totalSpent").asDouble());
    }

    @Test void daylightRuleAppliesAtRequestedTimeAndSiteBeforeSavingAnyChanges(){
        var options=json.readValue("""
                {"area":"solar","target":"planet","realOnly":true,"timeForwardOnly":true,"revealStartCoordinates":true}
                """,WorldFactory.Options.class);
        var solar=population.draw(options);
        var earth=new SystemModel.World(solar.salt(),solar.hostKey(),solar.title(),"earth",true,solar.backgroundExclusions(),solar.bodies());
        var rule=ObservationRules.startingAt(options,0,0);
        assertFalse(rule.allowDaylightObservation());
        assertTrue(rule.allowWebSearch());
        var keys=worlds.save(earth,rule);
        var reg=register("Bearer "+keys.agentKey(),REG_IP,new RunJournal.Registration("昼夜","test","test"));
        String token=(String)reg.get("runId");
        assertEquals(rule.forAgent(),reg.get("stationRule"));
        // Find a daytime longitude at the epoch; the opposite site is in darkness.
        double sun=sky.locate(sky.context(earth,0,0,0),"body:primary").alt_deg();
        double day=sun>0?0:180,night=sun>0?180:0;
        var baseline=journal.submit(token,STEP_IP,"night",observation("首次夜测",0d,night));
        var refused=assertThrows(ResponseStatusException.class,()->journal.submit(token,STEP_IP,"next",observation("尝试白天",120d,day)));
        assertEquals(422,refused.getStatusCode().value());
        assertEquals(1,journal.status(token).get("steps"));
        assertEquals(baseline.observation(),journal.latest(token));
        var resumed=journal.submit(token,STEP_IP,"next",observation("原站复测",60d,null));
        assertEquals(night,resumed.observation().station_lon_deg());
        assertEquals(baseline,journal.submit(token,STEP_IP,"night",observation("首次夜测",0d,night)));
        var enabled=json.readValue("{\"allowDaylightObservation\":true}",WorldFactory.Options.class);
        var allowed=worlds.save(earth,ObservationRules.startingAt(enabled,0,day));
        var other=register("Bearer "+allowed.agentKey(),REG_IP,new RunJournal.Registration("日间","test","test"));
        assertNotNull(journal.submit((String)other.get("runId"),STEP_IP,null,observation("白天",0d,null)).observation());

        db.update("UPDATE observatory_world SET settings=JSON_REMOVE(settings,'$.stationRule.allowDaylightObservation','$.stationRule.allowWebSearch','$.stationRule.revealLandingScope','$.stationRule.landingScope') WHERE owner_hash=?",
                worlds.inviteOwner(keys.agentKey()));
        var old=(WorldStore.AgentRule)journal.status(token).get("stationRule");
        assertTrue(old.allowDaylightObservation());
        assertTrue(old.allowWebSearch());
        assertFalse(old.revealLandingScope());assertNull(old.landingScope());
    }

    @Test void aStationOnAMoonCanObserveDuringLocalMiddayTotality(){
        var solar=population.draw(new WorldFactory.Options("solar","planet",true,null,null,null,null,true,false));
        var primary=solar.body("primary");
        var spin=new SystemModel.Spin(1,0,0,0,0,null,null);
        var planetOrbit=new SystemModel.Orbit(Vec.AU_KM,0,0,0,0,0,365,"ecliptic");
        var moonOrbit=new SystemModel.Orbit(400000,0,0,0,0,0,10,"ecliptic");
        var moon=new SystemModel.Body("moon","月面站","moon","giant","generated","",.01,1000,250,0,0,0,0,.2,.2,0,"",moonOrbit,spin);
        for(double radius:List.of(70000d,900d)){
            var planet=new SystemModel.Body("giant","遮挡天体","planet","primary","generated","",300,radius,250,0,0,0,0,.2,.2,0,"",planetOrbit,spin);
            var world=new SystemModel.World(5,"SUN","测试星系","moon",true,solar.backgroundExclusions(),List.of(primary,planet,moon));
            var view=sky.locate(sky.context(world,0,0,180),"body:primary");
            assertTrue(view.alt_deg()>80);
            var refs=new HashMap<String,String>();
            if(radius==70000){
                var stars=sky.catalogue(sky.observingSite(world,0,0,180,false),0,0,180,0,0,180,Stars.LIMIT,refs);
                assertTrue(stars.count()>0);
                assertFalse(refs.containsValue("body:primary"));
            }else{
                assertThrows(ResponseStatusException.class,()->sky.catalogue(sky.observingSite(world,0,0,180,false),0,0,180,0,0,180,Stars.LIMIT,refs));
                sky.catalogue(sky.observingSite(world,0,0,180,true),0,0,180,0,0,180,Stars.LIMIT,refs);
                assertTrue(refs.containsValue("body:primary"));
            }
        }
    }

    @Test void finiteExposureCollectsFluxOnBothSidesOfAnEclipseAndChecksDaylightInside(){
        var solar=population.draw(new WorldFactory.Options("solar","planet",true,null,null,null,null,true,false));
        var spin=new SystemModel.Spin(1,0,0,0,0,null,null);
        var giant=new SystemModel.Body("giant","行星","planet","primary","generated","",300,70000,250,0,0,0,0,.2,.2,0,"",
                new SystemModel.Orbit(Vec.AU_KM,0,0,0,0,0,365,"ecliptic"),spin);
        var moon=new SystemModel.Body("moon","站点","moon","giant","generated","",.01,1000,250,0,0,0,0,.2,.2,0,"",
                new SystemModel.Orbit(400000,0,0,0,0,0,.02,"ecliptic"),spin);
        var w=new SystemModel.World(5,"SUN","测试","moon",true,solar.backgroundExclusions(),List.of(solar.body("primary"),giant,moon));
        var site=new WorldStore.Coordinates(0,180);
        var allow=new WorldStore.StationRule(WorldStore.Movement.fixed,0,180,false,true,true);
        var start=sky.locate(sky.context(w,-100,0,180),"body:primary");
        assertNotNull(start.mag_g());
        assertNull(sky.locate(sky.context(w,0,0,180),"body:primary").mag_g());
        var field=Exposure.integrate(sky,new WorldStore.Game(w,allow),-100,site,200,start.az_deg(),start.alt_deg(),3,CatalogDetector.Band.G,6);
        var sun=field.rows().stream().filter(r->"body:primary".equals(field.refs().get(r.id()))).findFirst().orElseThrow();
        double ratio=Bands.flux(sun.mag_g()-start.mag_g());
        assertTrue(ratio>.35 && ratio<.7,"integrated solar flux fraction "+ratio);
        var night=new WorldStore.Game(w,new WorldStore.StationRule(false,0,180,false));
        // Start and end in totality, with an uneclipsed daytime interval in between.
        sky.observingSite(w,0,0,180,false);sky.observingSite(w,1728,0,180,false);
        assertThrows(ResponseStatusException.class,()->Exposure.integrate(sky,night,0,site,1728,0,0,.1,CatalogDetector.Band.G,6));
    }

    @Test void risingSunContributesOnlyForTheVisiblePartOfTheExposure(){
        var solar=population.draw(new WorldFactory.Options("solar","planet",true,null,null,null,null,true,false));
        var w=new SystemModel.World(6,"SUN","地平线测试","earth",true,solar.backgroundExclusions(),List.of(solar.body("primary"),solar.body("earth")));
        double lon=0;
        while(lon<360){
            if(sky.locate(sky.context(w,0,0,lon),"body:primary").alt_deg()<0 &&
               sky.locate(sky.context(w,600,0,lon),"body:primary").alt_deg()>0)break;
            lon++;
        }
        assertTrue(lon<360);
        double lo=0,hi=600;
        for(int i=0;i<18;i++){
            double mid=(lo+hi)/2;
            if(sky.locate(sky.context(w,mid,0,lon),"body:primary").alt_deg()<0)lo=mid;else hi=mid;
        }
        var rule=new WorldStore.StationRule(WorldStore.Movement.fixed,0,lon,false,true,true);
        var start=sky.locate(sky.context(w,hi-120,0,lon),"body:primary");
        var end=sky.locate(sky.context(w,hi+120,0,lon),"body:primary");
        assertNull(start.mag_g());assertNotNull(end.mag_g());
        var field=Exposure.integrate(sky,new WorldStore.Game(w,rule),hi-120,new WorldStore.Coordinates(0,lon),240,
                start.az_deg(),start.alt_deg(),1,CatalogDetector.Band.G,6);
        var sun=field.rows().stream().filter(r->"body:primary".equals(field.refs().get(r.id()))).findFirst().orElseThrow();
        assertEquals(.5,Bands.flux(sun.mag_g()-end.mag_g()),.025);
    }

    @Test void agentRowsExposeObserverRadialVelocityAndKeepOldRepliesReadable() {
        var solar=population.draw(new WorldFactory.Options("solar","planet",true,null,null,null,null,true,false));
        var earth=new SystemModel.World(solar.salt(),solar.hostKey(),solar.title(),"earth",true,solar.backgroundExclusions(),solar.bodies());
        var invite=worlds.save(earth,new WorldStore.StationRule(WorldStore.Movement.coordinates,0,0,false,true,true));
        var registered=register("Bearer "+invite.agentKey(),REG_IP,new RunJournal.Registration("测量","测试","测试"));
        String id=(String)registered.get("runId"),token=(String)registered.get("runId");
        var action=new RunJournal.Action("observation","测量天体运动","全天基准",null,0d,null,null,null,null,180d,6d,null);
        var reply=journal.submit(token,STEP_IP,"rv",action);
        var sources=reply.observation().sources();
        var frame=Arrays.asList(archives.frame(id,1));
        var star=frame.stream().filter(s->s.ref().startsWith("star:")&&sources.get(s.number().ordinal()-1).radial_velocity_kms()!=null)
                .findFirst().orElseThrow();
        var local=frame.stream().filter(s->s.ref().startsWith("body:")).findFirst().orElseThrow();
        for(var s:List.of(star,local)){
            var row=sources.get(s.number().ordinal()-1);
            assertEquals(archives.frameTarget(id,1,s.ref()).radial_velocity_kms(),row.radial_velocity_kms(),1e-8);
            assertEquals(Set.of("number","az_deg","alt_deg","mag_g","mag_bp","mag_rp","mag_v","angular_diameter_arcsec",
                    "illuminated_fraction","spectral_type","radial_velocity_kms"),Set.copyOf(json.valueToTree(row).propertyNames()));
        }
        assertTrue(sources.stream().anyMatch(s->s.radial_velocity_kms()==null));
        assertEquals(reply.observation(),journal.latest(token));assertEquals(reply,journal.savedReply(id,1));
        assertEquals(reply,journal.submit(token,STEP_IP,"rv",action));

        var old=json.valueToTree(reply);
        for(var row:old.path("observation").path("sources"))
            ((tools.jackson.databind.node.ObjectNode)row).remove("radial_velocity_kms");
        db.update("UPDATE observatory_step SET response=? WHERE run_id=? AND step_no=1",journal.zip(old),id);
        assertEquals(sources.size(),journal.latest(token).sources().size());
        assertNull(journal.savedReply(id,1).observation().sources().get(star.number().ordinal()-1).radial_velocity_kms());
    }
    @Test void registrationRequiresBothFieldsAndIsSearchable() {
        String invite=invitation();
        assertThrows(ResponseStatusException.class,()->register(invite,REG_IP,new RunJournal.Registration("试验",null,"模型")));
        assertThrows(ResponseStatusException.class,()->register(invite,REG_IP,new RunJournal.Registration("试验","框架"," ")));
        var registered=register(invite,REG_IP,new RunJournal.Registration("同名","框架甲","模型甲"));
        var other=register(invite,REG_IP,new RunJournal.Registration("同名","框架乙","模型乙"));
        assertNotEquals(registered.get("runId"),other.get("runId"));
        assertFalse(registered.containsKey("runKey"));
        String id=(String)registered.get("runId");
        var result=(List<?>)archives.list("all","模型甲",0,null).get("items");
        assertTrue(result.stream().anyMatch(obj->id.equals(((Map<?,?>)obj).get("id"))));
        assertEquals("框架甲",archives.archive(id).get("harness"));
        assertEquals(REG_IP,archives.archive(id).get("registrationIp"));
        assertFalse(registered.containsKey("registrationIp"));
        assertEquals("模型乙",journal.status((String)other.get("runId")).get("model"));
        assertThrows(ResponseStatusException.class,()->journal.status(invite));
    }
    @Test void adminCanCorrectIdentityAfterFilingAndFillMissingLegacyNames(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp)throws Exception {
        var run=register(invitation(),REG_IP,new RunJournal.Registration("巡天","旧框架","旧模型"));
        String id=(String)run.get("runId"),auth=(String)run.get("runId");
        journal.submit(auth,STEP_IP,null,statement("final","完成"));
        journal.file(id,true);
        var uuid=UUID.fromString(id);
        var modelOnly=new RunJournal.RunIdentity(null,"  修正模型  ",null);
        assertEquals(new RunJournal.RunIdentity("巡天","修正模型","旧框架"),journalApi.editIdentity(uuid,modelOnly));
        var renameOnly=new RunJournal.RunIdentity("  苍穹巡天员  ",null,null);
        assertEquals(new RunJournal.RunIdentity("苍穹巡天员","修正模型","旧框架"),journalApi.editIdentity(uuid,renameOnly));
        assertThrows(ResponseStatusException.class,()->journalApi.editIdentity(uuid,new RunJournal.RunIdentity("不应保存","改动","a\nb")));
        assertThrows(ResponseStatusException.class,()->journalApi.editIdentity(uuid,new RunJournal.RunIdentity(null,null," ")));
        for(var invalid:List.of(" ","巡\n天","名".repeat(81))){
            assertThrows(ResponseStatusException.class,()->journalApi.editIdentity(uuid,new RunJournal.RunIdentity(invalid,null,null)));
        }
        var names=new RunJournal.RunIdentity("苍穹巡天员","修正模型","修正框架");
        assertEquals(names,journalApi.editIdentity(uuid,new RunJournal.RunIdentity(null,null,"修正框架")));
        assertEquals(names,journalApi.editIdentity(uuid,names));
        assertEquals(REG_IP,archives.archive(id).get("registrationIp"));
        assertEquals(names.agentName(),archives.archive(id).get("agentName"));
        assertEquals("修正模型",journal.agentTimeline(id,0).model());
        assertEquals(names.agentName(),journal.agentTimeline(id,0).agentName());
        assertEquals("修正框架",journal.status(auth).get("harness"));
        var hits=(List<?>)archives.list("archived",names.agentName(),0,null).get("items");
        assertTrue(hits.stream().anyMatch(hit->id.equals(((Map<?,?>)hit).get("id"))));
        var file=temp.resolve("manifest.json");
        videos.writeManifest(id,file);
        var manifest=json.readTree(file.toFile());
        assertEquals(names.agentName(),manifest.get("agentName").asString());
        assertEquals("修正模型",manifest.get("model").asString());
        assertEquals("修正框架",manifest.get("harness").asString());

        db.update("DELETE FROM observatory_run_identity WHERE run_id=?",id);
        assertEquals(new RunJournal.RunIdentity("旧档巡天员","未记录","未记录"),
                journalApi.editIdentity(uuid,new RunJournal.RunIdentity("旧档巡天员",null,null)));
        assertEquals(new RunJournal.RunIdentity("旧档巡天员","修正模型","未记录"),journalApi.editIdentity(uuid,modelOnly));
        assertNull(archives.archive(id).get("registrationIp"));
        var missing=assertThrows(ResponseStatusException.class,()->journalApi.editIdentity(UUID.randomUUID(),names));
        assertEquals(404,missing.getStatusCode().value());
    }
    @Test void forwardOnlyObservationsUseEachRunsLastAcceptedTime() {
        var reg=new RunJournal.Registration("巡天","test harness","test model");
        String invite=invitation(true);
        String a=(String)register(invite,REG_IP,reg).get("runId");
        String b=(String)register(invite,REG_IP,reg).get("runId");
        assertEquals(422,assertThrows(ResponseStatusException.class,
                ()->journal.submit(a,STEP_IP,null,observation("开局前",-1d,null))).getStatusCode().value());
        var first=observation("首测",0d,null);
        var original=journal.submit(a,STEP_IP,"first",first);
        journal.submit(a,STEP_IP,null,observation("前进",12.5,null));
        journal.submit(a,STEP_IP,null,statement("note","保存测量目的"));
        assertEquals(12.5,journal.submit(a,STEP_IP,null,observation("同一时刻",12.5,null)).observation().t_seconds());
        assertEquals(12.5,journal.submit(a,STEP_IP,null,observation("沿用时刻",null,null)).observation().t_seconds());
        assertEquals(422,assertThrows(ResponseStatusException.class,
                ()->journal.submit(a,STEP_IP,null,observation("回到更早的时刻",12.49,null))).getStatusCode().value());
        assertEquals(original,journal.submit(a,STEP_IP,"first",first));
        assertEquals(5,journal.status(a).get("steps"));
        assertEquals(12.5,journal.latest(a).t_seconds());
        assertEquals(2d,journal.submit(b,STEP_IP,null,observation("另一条时间线",2d,null)).observation().t_seconds());
        String free=(String)register(invitation(false),REG_IP,reg).get("runId");
        journal.submit(free,STEP_IP,null,observation("基准",4d,null));
        assertEquals(-2d,journal.submit(free,STEP_IP,null,observation("历史时刻",-2d,null)).observation().t_seconds());
    }
    @Test void movementAndDisclosurePersistPerAgentAndPerStep(){
        var solar=population.draw(new WorldFactory.Options("solar","planet",true,null,null,null,null,true,false));
        var moon=new SystemModel.World(solar.salt(),solar.hostKey(),solar.title(),"moon",true,solar.backgroundExclusions(),solar.bodies());
        var reg=new RunJournal.Registration("巡天","test","test");
        var move=new WorldStore.SurfaceMove(90d,Math.PI*moon.station().surface().aKm()/2);
        var travel=new RunJournal.Action("observation","测视差","沿赤道向东",null,null,null,null,null,null,1d,2d,null,move);
        var teleport=new RunJournal.Action("observation","测地平","另选站点",null,null,-30d,61d,null,null,1d,2d,null);
        for(var mode:WorldStore.Movement.values()){
            for(boolean reveal:List.of(true,false)){
                var rule=new WorldStore.StationRule(mode,0,145,false,reveal,true);
                var keys=worlds.save(moon,rule);
                String invite="Bearer "+keys.agentKey();
                var registered=register(invite,REG_IP,reg);
                String token=(String)registered.get("runId"),id=(String)registered.get("runId");
                assertEquals(rule.forAgent(),registered.get("stationRule"));
                assertEquals(reveal?145d:null,rule.forAgent().lon());
                assertEquals(rule.forAgent(),journal.status(token).get("stationRule"));
                var original=journal.submit(token,STEP_IP,null,observation("原地",null,null)).observation();
                assertEquals(reveal?145d:null,original.station_lon_deg());
                if(mode==WorldStore.Movement.surface){
                    assertThrows(ResponseStatusException.class,()->journal.submit(token,STEP_IP,null,teleport));
                    var reply=journal.submit(token,STEP_IP,"move-east",travel);
                    assertEquals(reply,journal.submit(token,STEP_IP,"move-east",travel));
                    journal.submit(token,STEP_IP,null,statement("note","记下基线"));
                    var next=journal.submit(token,STEP_IP,null,travel).observation();
                    var steps=(List<?>)archives.archive(id).get("steps");
                    assertEquals(-125d,((RunJournal.Event)steps.get(1)).lon(),1e-9);
                    assertEquals(-35d,((RunJournal.Event)steps.get(3)).lon(),1e-9);
                    assertEquals(next,journal.savedReply(id,4).observation());
                    if(reveal)assertEquals(-35d,next.station_lon_deg(),1e-9);
                    else assertNull(next.station_lon_deg());
                    assertEquals(move,journal.agentTimeline(id,0).steps().get(1).move());
                }else{
                    assertThrows(ResponseStatusException.class,()->journal.submit(token,STEP_IP,null,travel));
                    if(mode==WorldStore.Movement.coordinates){
                        if(!reveal)assertThrows(ResponseStatusException.class,()->journal.submit(token,STEP_IP,null,observation("只改东经",null,7d)));
                        assertEquals(61d,journal.submit(token,STEP_IP,null,teleport).observation().station_lon_deg());
                        assertEquals(61d,journal.submit(token,STEP_IP,null,observation("留在原地",null,null)).observation().station_lon_deg());
                    }else assertThrows(ResponseStatusException.class,()->journal.submit(token,STEP_IP,null,teleport));
                }
                if(!reveal){
                    assertNull(journal.agentTimeline(id,0).steps().get(0).lon());
                    if(mode!=WorldStore.Movement.coordinates){
                        journal.submit(token,STEP_IP,null,statement("final","结束"));
                        assertTrue(journal.agentTimeline(id,0).steps().stream().allMatch(e->e.lat()==null&&e.lon()==null));
                        assertNull(journal.latest(token).station_lat_deg());
                    }
                }
                String second=(String)register(invite,REG_IP,reg).get("runId");
                var baseline=journal.submit(second,STEP_IP,null,observation("独立起点",null,null)).observation();
                assertEquals(original.station_lon_deg(),baseline.station_lon_deg());
            }
        }
    }

    @Test void surfaceNavigationCrossesPolesAndValidatesBothInputs(){
        var from=new WorldStore.Coordinates(80,13);
        var dest=new WorldStore.SurfaceMove(0d,Math.toRadians(20)*1000).destination(from,Ellipsoid.sphere(1000));
        assertEquals(80,dest.lat(),1e-9);assertEquals(-167,dest.lon(),1e-9);
        assertEquals(from,new WorldStore.SurfaceMove(123d,0d).destination(from,Ellipsoid.sphere(1000)));
        for(var bad:List.of(new WorldStore.SurfaceMove(null,1d),new WorldStore.SurfaceMove(0d,null),
                new WorldStore.SurfaceMove(0d,-1d),new WorldStore.SurfaceMove(Double.NaN,1d)))
            assertThrows(ResponseStatusException.class,()->bad.destination(from,Ellipsoid.sphere(1000)));
    }

    @Test void roundIdentifiersDisambiguateSourcesAcrossNonObservationSteps(){
        String id=(String)register(invitation(),REG_IP,new RunJournal.Registration("巡天","test","test")).get("runId");
        journal.submit(id,STEP_IP,null,statement("note","开场"));
        var first=journal.submit(id,STEP_IP,null,observation("基准",0d,null)).observation();
        assertEquals(2,first.step());
        assertEquals("1.10",json.valueToTree(first).at("/sources/9/number").asString());
        journal.submit(id,STEP_IP,null,statement("conclusion","视星等 2.10，相距 1.10 度。"));
        var repeat=observation("复测＃1.10",60d,null);
        var second=journal.submit(id,STEP_IP,"repeat",repeat);
        assertEquals(4,second.step());
        assertEquals(2,second.observation().round());
        assertEquals(first.sources().get(9).az_deg(),second.observation().az());
        assertEquals(second,journal.submit(id,STEP_IP,"repeat",repeat));
        assertEquals(second.observation(),journal.latest(id));
        for(String wrong:List.of("#3.1","#2.123456","#2","#1.10.2","第2步#2.10")){
            assertThrows(ResponseStatusException.class,()->journal.submit(id,STEP_IP,null,statement("note",wrong)));
        }
        var action=json.readValue("""
            {"type":"note","text":"对照2.10号天体、编号1.10与#1.1。","references":[{"number":"2.10"}]}
            """,RunJournal.Action.class);
        journal.submit(id,STEP_IP,null,action);
        var steps=journal.agentTimeline(id,0).steps();
        assertTrue(steps.get(2).references().isEmpty());
        assertEquals(List.of(new RunJournal.Citation(4,new CatalogNumber(2,10)),
                new RunJournal.Citation(2,new CatalogNumber(1,10)),new RunJournal.Citation(2,new CatalogNumber(1,1))),
                steps.getLast().references());
        assertThrows(tools.jackson.core.JacksonException.class,()->json.readValue(
                "{\"type\":\"note\",\"references\":[{\"number\":2.10}]}",RunJournal.Action.class));
    }

    @Test void oldIntegerCatalogsKeepTheirNumbersAndCountTowardsFutureRounds(){
        String id=(String)register(invitation(),REG_IP,new RunJournal.Registration("历史存档","test","test")).get("runId");
        var action=observation("基准",0d,null);
        var reply=journal.submit(id,STEP_IP,"old",action);
        var old=json.valueToTree(reply);
        ((tools.jackson.databind.node.ObjectNode)old.get("observation")).remove("round");
        int ordinal=0;
        for(var source:old.at("/observation/sources"))
            ((tools.jackson.databind.node.ObjectNode)source).put("number",++ordinal);
        var target=Arrays.stream(archives.frame(id,1)).filter(t->new CatalogNumber(1,1).equals(t.number())).findFirst().orElseThrow();
        var frame=(tools.jackson.databind.node.ObjectNode)json.valueToTree(target);
        frame.put("number",1);
        db.update("UPDATE observatory_step SET response=?,sky=? WHERE run_id=? AND step_no=1",
                journal.zip(old),journal.zip(List.of(frame)),id);
        assertEquals(old,json.valueToTree(journal.submit(id,STEP_IP,"old",action)));
        var follow=journal.submit(id,STEP_IP,null,observation("复核第1步#1",60d,null)).observation();
        assertEquals(2,follow.round());
        assertEquals(target.az(),follow.az());
        assertEquals(List.of(new RunJournal.Citation(1,new CatalogNumber(0,1))),
                journal.agentTimeline(id,0).steps().getLast().references());
    }

    @Test void capturesAreNumberedAndImmutableAndReferencesArePrivate() {
        String invite=invitation();
        var reg=new RunJournal.Registration("巡天","test harness","test model");
        var a=register(invite,REG_IP,reg);String id=(String)a.get("runId"),key=(String)a.get("runId");
        String other=(String)register(invite,REG_IP,reg).get("runId");
        assertThrows(ResponseStatusException.class,()->journal.submit(key,STEP_IP,null,observation(" ",0d,null)));
        assertThrows(ResponseStatusException.class,()->journal.submit(key,STEP_IP,null,observation("改变站点",0d,12d)));
        var first=observation("全天基准",0d,null);
        var result=journal.submit(key,STEP_IP,"obs-1",first);
        var rows=result.observation().sources();assertTrue(rows.size()>2);
        for(int i=0;i<rows.size();i++)assertEquals(new CatalogNumber(1,i+1),rows.get(i).number());
        assertEquals(result,journal.submit(key,"198.51.100.27","obs-1",first));
        assertEquals(409,assertThrows(ResponseStatusException.class,()->journal.submit(key,STEP_IP,"obs-1",observation("改变时刻",1d,null))).getStatusCode().value());
        assertThrows(ResponseStatusException.class,()->journal.submit(other,STEP_IP,null,statement("note","引用#1.1")));
        assertEquals(0,journal.status(other).get("steps"));
        var next=journal.submit(key,STEP_IP,null,observation("用#1.1的原始方向复测",60d,null)).observation();
        assertEquals(rows.get(0).az_deg(),next.az());assertEquals(rows.get(0).alt_deg(),next.alt());
        assertEquals(next,journal.latest(key));assertEquals(result,journal.savedReply(id,1));
        var sky=archives.frame(id,1);
        var named=Arrays.stream(sky).filter(s->s.number()!=null&&s.details().spectral_type()!=null).findFirst().orElseThrow();
        assertNotNull(archives.frameTarget(id,1,named.ref()).absolute_kind());
        var measured=rows.get(named.number().ordinal()-1);
        assertEquals(measured.mag_g(),named.mag());
        assertEquals(measured.spectral_type(),named.details().spectral_type());
        var oldFrame=List.of(Map.of("az",named.az(),"alt",named.alt(),"mag",named.mag(),"name",named.name(),"ref",named.ref(),"number",named.number()));
        db.update("UPDATE observatory_step SET sky=? WHERE run_id=? AND step_no=1",journal.zip(oldFrame),id);
        var recovered=archives.frame(id,1)[0];
        assertEquals(named.mag(),recovered.mag());assertEquals(named.ref(),recovered.ref());
        assertEquals(measured.mag_bp(),recovered.details().mag_bp());
        assertEquals(measured.spectral_type(),recovered.details().spectral_type());
        var selected=Arrays.stream(sky).filter(t->new CatalogNumber(1,1).equals(t.number())).findFirst().orElseThrow();
        var events=(List<?>)archives.archive(id).get("steps");
        assertEquals(selected.ref(),((RunJournal.Event)events.get(1)).references().get(0).ref());
        assertEquals(STEP_IP,((RunJournal.Event)events.get(0)).sourceIp());
        var blind=journal.agentTimeline(id,0);
        assertEquals(2,blind.totalSteps());assertFalse(blind.finished());
        assertEquals(List.of(new RunJournal.Citation(1,new CatalogNumber(1,1))),blind.steps().get(1).references());
        assertEquals(blind.steps().subList(1,2),journal.agentTimeline(id,1).steps());
        assertTrue(journal.agentTimeline(id,2).steps().isEmpty());
        assertEquals("finished",journal.submit(key,STEP_IP,null,statement("final","复测结束")).status());
        assertEquals(409,assertThrows(ResponseStatusException.class,()->journal.submit(key,STEP_IP,null,first)).getStatusCode().value());
        assertEquals(result,journal.submit(key,"198.51.100.27","obs-1",first));
    }
}
