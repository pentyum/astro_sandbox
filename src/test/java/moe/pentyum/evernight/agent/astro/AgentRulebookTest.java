package moe.pentyum.evernight.agent.astro;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AgentRulebookTest {
    private final JsonMapper json=JsonMapper.builder().build();

    private ObservationWorld.StationRule rule(String options){
        return ObservationRules.startingAt(json.readValue(options,GameOptions.class),12.345,-67.891);
    }

    private static String text(ObservationWorld.AgentRule rule,String topic){
        return String.join("\n",AgentRulebook.read(rule,topic).lines());
    }

    @Test void agentCanFindImageAssumptionsAndExclusionsThroughTheRulesEndpoint()throws Exception{
        var station=rule("""
                {"observationMode":"image","revealStartCoordinates":false,"revealLandingScope":false}
                """);
        var agent=new Accounts.Agent(1,"test-key");
        var accounts=mock(Accounts.class);
        var journal=mock(RunJournal.class);
        when(accounts.agent("Bearer test")).thenReturn(agent);
        when(journal.agentRun(agent,"run")).thenReturn("run");
        when(journal.gameForRun("run")).thenReturn(new ObservationWorld.Game(null,station));
        var api=MockMvcBuilders.standaloneSetup(new AgentRunApi(journal,new ProxySource(new MockEnvironment()),accounts,json)).build();
        var response=api.perform(get("/api/agent/rules").param("topic","physics")
                        .header("Authorization","Bearer test").header("X-Astro-Run","run"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        var page=json.readValue(response,AgentRulebook.Page.class);
        String model=String.join("\n",page.lines());
        var overview=AgentRulebook.read(station.forAgent(),"overview");
        assertEquals(page.title(),overview.topics().get("physics"));
        assertTrue(overview.lines().stream().anyMatch(line->line.contains("rules physics")));
        String observe=text(station.forAgent(),"observe");
        for(String term:new String[]{"rules physics","FITS","Jy","DQ","MAGZP","PIXSCALE"})
            assertTrue(observe.contains(term),term);
        for(String term:new String[]{"固有光变曲线","Gaia DR3","2.5 等","Johnson V","目录","遗漏",
                "Bond 反照率","极扁率","赤道扁率","参考椭球","投影轴比",
                "朗伯散射","共用一个几何反照率","未模拟分波段反照率","表面反照率处处相同","地形","云层","表面纹理",
                "晨昏线","二次反照","本影","半影","光心","PSF","泊松","高斯读出噪声","FULLWELL","JYPERE",
                "bias","平场误差","鬼影","宇宙线","天光背景","天光发射线","黄道光","流量定标误差",
                "大气折射","当地大气消光","仪器入射角衰减"})
            assertTrue(model.contains(term),term);
        assertTrue(model.contains("本局开启随机测光误差"));
        for(String term:new String[]{"12.345","-67.891","按正通量和实测信噪比至少 5 检出","视向速度取最接近"})
            assertFalse(model.contains(term),term);
    }

    @Test void bothModesExplainAlbedosAndShapesWithoutGivingAwayTheStation(){
        for(var mode:ObservationWorld.Mode.values()){
            var agent=rule("""
                    {"observationMode":"%s","area":"any","host":"SUN","revealStartCoordinates":false}
                    """.formatted(mode)).forAgent();
            var overview=AgentRulebook.read(agent,"overview");
            assertTrue(overview.topics().get("physics").contains("椭率"));
            assertTrue(overview.topics().get("physics").contains("反照率"));
            String model=text(agent,"physics");
            for(String term:new String[]{"几何反照率 A_g","Bond 反照率 A_B","1 − A_B","A_g × 半径²","未模拟分波段反照率",
                    "极扁率 f = (a − c) / a","赤道扁率 = (a − b) / a","JPL Horizons","A_g = A_B = 0.30","a = b = c",
                    "L + (H − L) × u","默认区间为 [0.08, 0.72)","min(0.90, A_g × (0.70 + 0.50 × v))",
                    "[0.10, 0.70)","A_B 固定为 0.22","0.03 × x²","0.02 × x²","R / ∛(1 − f)","c = a × (1 − f)",
                    "不会重新抽取","自定义对局","历史对局",mode==ObservationWorld.Mode.image?"投影轴比":"等投影面积圆"})
                assertTrue(model.contains(term),mode+" "+term);
            for(String term:new String[]{"SUN",GenerationRules.defaults().seed(),"12.345","-67.891"})
                assertFalse(model.contains(term),term);
        }
    }

    @Test void onlySystemsAllowedByTheDisclosedScopeAreExplained(){
        for(var mode:ObservationWorld.Mode.values()){
            var solar=rule("""
                    {"area":"solar","observationMode":"%s"}
                    """.formatted(mode)).forAgent();
            String local=text(solar,"physics");
            assertTrue(local.contains("太阳系内"));
            assertTrue(local.contains("JPL Horizons"));
            assertTrue(local.contains("NAIF PCK 00011"));
            assertFalse(text(solar,"overview").contains("随机生成"));
            for(String term:new String[]{"系外行星","随机行星","随机卫星","0.03 × x²","[0.08, 0.72)"})
                assertFalse(local.contains(term),term);

            var extra=rule("""
                    {"area":"extra","observationMode":"%s","gameMode":"management"}
                    """.formatted(mode)).forAgent();
            String remote=text(extra,"physics");
            assertFalse(remote.contains("太阳系内"));
            assertFalse(remote.contains("JPL Horizons"));
            assertFalse(remote.contains("NAIF PCK 00011"));
            assertFalse(text(extra,"overview").contains("地球已排除"));
            assertTrue(remote.contains("已确认系外行星"));
            assertTrue(remote.contains("随机行星"));
            assertTrue(remote.contains("随机卫星"));
        }
    }

    @Test void realOnlyAndMoonLandingsFilterSystemsButKeepObservableCompanions(){
        var real=text(rule("""
                {"area":"extra","realOnly":true}
                """).forAgent(),"physics");
        assertTrue(real.contains("A_g = A_B = 0.30"));
        assertFalse(real.contains("JPL Horizons"));
        assertFalse(real.contains("随机行星"));
        assertFalse(real.contains("随机卫星"));

        var moon=text(rule("""
                {"area":"extra","target":"moon"}
                """).forAgent(),"physics");
        assertFalse(moon.contains("已确认系外行星"));
        assertTrue(moon.contains("随机卫星"));
        assertTrue(moon.contains("随机行星"));
        var realMoon=text(rule("""
                {"area":"any","target":"moon","realOnly":true}
                """).forAgent(),"physics");
        assertTrue(realMoon.contains("JPL Horizons"));
        assertFalse(realMoon.contains("已确认系外行星"));
        assertFalse(realMoon.contains("随机卫星"));
    }

    @Test void hiddenScopesGiveIdenticalRulesAndOldSnapshotsHaveAGenericFallback(){
        var local=rule("""
                {"area":"solar","target":"moon","realOnly":true,"revealLandingScope":false}
                """).forAgent();
        var remote=rule("""
                {"area":"extra","target":"planet","realOnly":false,"revealLandingScope":false}
                """).forAgent();
        for(String topic:new String[]{"overview","physics"})
            assertEquals(AgentRulebook.read(local,topic),AgentRulebook.read(remote,topic));
        var legacy=new ObservationWorld.StationRule(false,0,0,true).forAgent();
        for(var agent:new ObservationWorld.AgentRule[]{local,legacy}){
            String model=text(agent,"physics");
            for(String term:new String[]{"开局范围未公开","JPL Horizons","已确认系外行星","随机行星","随机卫星"})
                assertTrue(model.contains(term),term);
        }
    }

    @Test void samplingFlagsAndReferenceAmplitudeHaveDifferentEffects(){
        var disabled=rule("""
                {"observationMode":"image","gameMode":"management","photometricNoise":false,
                 "fluxNoisePercent":0.75,"astrometricNoise":true,"seeingEnabled":false}
                """).forAgent();
        String model=text(disabled,"physics");
        assertTrue(model.contains("0.75%"));
        assertTrue(model.contains("本局关闭随机测光误差"));
        assertTrue(model.contains("便携镜再乘勘测误差倍率"));
        assertTrue(model.contains("高斯定位误差"));
        assertFalse(AgentRulebook.read(disabled,"overview").topics().containsKey("seeing"));

        var zero=rule("""
                {"observationMode":"image","photometricNoise":true,"fluxNoisePercent":0,"astrometricNoise":false}
                """).forAgent();
        assertTrue(text(zero,"overview").contains("随机测光误差关闭"));
        assertTrue(text(zero,"physics").contains("仍按默认参考误差"));
        assertTrue(text(zero,"physics").contains("本局不加入随机定位偏移"));
        assertTrue(text(zero,"seeing").contains("PSFFWHM"));
    }

    @Test void cataloguesKeepTheOriginalDetectionAndNumberingInstructions(){
        var catalog=rule("{}").forAgent();
        assertTrue(text(catalog,"observe").contains("observation.sources"));
        assertTrue(text(catalog,"observe").contains("#2.10"));
        assertTrue(text(catalog,"physics").contains("实测信噪比至少 5"));
        for(String topic:new String[]{"overview","observe","physics","seeing"}){
            String rules=text(catalog,topic);
            assertFalse(rules.contains("FITS"));
            assertFalse(rules.contains("RDNOISE"));
        }
    }
}
