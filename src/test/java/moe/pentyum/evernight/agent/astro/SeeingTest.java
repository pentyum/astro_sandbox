package moe.pentyum.evernight.agent.astro;

import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static java.lang.Math.*;
import static org.junit.jupiter.api.Assertions.*;

class SeeingTest {
    private static ObservationWorld.Game game(long seed,double mass,Seeing.Config seeing){
        return game(seed,mass,288,seeing);
    }
    private static ObservationWorld.Game game(long seed,double mass,double temperature,Seeing.Config seeing){
        var body=new SystemModel.Body("p1","测试天体","planet","primary","generated","",mass,6371,temperature,0,0,0,0,0,0,0,"",null,null);
        var world=new SystemModel.World(seed,"host","",body.key(),false,List.of(),List.of(body));
        var rule=new ObservationWorld.StationRule(ObservationWorld.Movement.coordinates,0,0,false,false,true,true,1,true,false,null,true,1,null,seeing);
        return new ObservationWorld.Game(world,rule,null,java.util.Map.of(body.key(),temperature));
    }
    private static double sample(ObservationWorld.Game game,double lat,double lon){
        return Seeing.at(game,new ObservationWorld.Coordinates(lat,lon));
    }
    @Test void jeansFluxRespondsToSpeciesTemperatureAndSavedParameters(){
        var cfg=ObservationRules.startingAt(null,0,0).seeing();
        var cold=Seeing.atmosphere(game(1,.1,200,cfg));
        var hot=Seeing.atmosphere(game(1,.1,1000,cfg));
        assertEquals(cold.escapeKms(),hot.escapeKms());
        assertEquals(800,cold.exobaseK());
        assertEquals(List.of("H₂","He","N₂","O₂","CO₂"),cold.gases().stream().map(g->g.gas().symbol()).toList());
        assertEquals(List.of(false,false,true,true,true),cold.gases().stream().map(Seeing.GasResult::retained).toList());
        assertTrue(cold.present());assertFalse(hot.present());
        assertEquals(0,sample(game(1,.1,1000,cfg),10,5));
        var h=Seeing.GASES.getFirst();
        double unitLambdaSpeed=sqrt(2*1.380649e-23*300/(h.massU()*1.66053906892e-27))/1000;
        var test=Seeing.retention(h,unitLambdaSpeed,300,1);
        assertEquals(1,test.lambda(),1e-14);
        assertEquals(2e6/E,test.escapeFluxPpm(),1e-8);
        assertTrue(Seeing.retention(h,unitLambdaSpeed,300,test.escapeFluxPpm()).retained());
        assertFalse(Seeing.retention(h,unitLambdaSpeed,300,nextDown(test.escapeFluxPpm())).retained());
        assertEquals(0,Seeing.retention(h,3,0,1).escapeFluxPpm());
        assertEquals(1e6,Seeing.retention(h,0,0,1).escapeFluxPpm());
    }

    @Test void legacySnapshotKeepsItsOwnCutoffUntilCopiedIntoANewGame(){
        var json=tools.jackson.databind.json.JsonMapper.builder().build();
        var cfg=json.readValue("""
                {"correlationDeg":15,"medianArcsec":2,"logScatter":0,"escapeThresholdKms":5}
                """,Seeing.Config.class);
        var game=game(1,.1,200,cfg);
        assertFalse(Seeing.atmosphere(game).present());
        assertTrue(AgentRulebook.read(game.rule().forAgent(),"seeing").lines().stream().anyMatch(line->line.contains("5.0 km/s")));
        var next=game.rule().forNewMatch().seeing();
        assertNotNull(next.thermal());assertNull(next.escapeThresholdKms());
        assertEquals(2,next.medianArcsec());
        assertFalse(json.writeValueAsString(next).contains("escapeThresholdKms"));
        assertEquals(next,json.readValue(json.writeValueAsString(next),Seeing.Config.class));
    }

    @Test void bothOpeningModesAdvertiseAndValidateThermalSettings(){
        var json=tools.jackson.databind.json.JsonMapper.builder().build();
        var controls=ObservationRules.CONTROLS.stream().filter(c->c.field().key().equals("seeingEnabled"))
                .findFirst().orElseThrow().extraParameters();
        assertTrue(controls.containsAll(List.of(ObservationRules.EXOBASE_FACTOR,ObservationRules.ESCAPE_PPM)));
        for(String mode:List.of("classic","management")){
            var input=json.createObjectNode().put("gameMode",mode).put("seeingTemperatureFactor",7).put("seeingMaxEscapeFluxPpm",.5);
            var settings=ObservationRules.startingAt(json.treeToValue(input,GameOptions.class),0,0);
            assertEquals(new Seeing.Thermal(7,.5),settings.forAgent().seeing().thermal());
            input.put("seeingMaxEscapeFluxPpm",0);
            assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    ()->ObservationRules.startingAt(json.treeToValue(input,GameOptions.class),0,0));
            input.put("seeingMaxEscapeFluxPpm",1).put("seeingTemperatureFactor",-1);
            assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    ()->ObservationRules.startingAt(json.treeToValue(input,GameOptions.class),0,0));
        }
    }

    @Test void fixedReferenceTemperatureIncludesBothSunsBondAlbedoAndGreenhouse(){
        var orbit=new SystemModel.Orbit(Vec.AU_KM,0,0,0,0,0,365,"ecliptic");
        var primary=new SystemModel.Body("a","A","star","bary","catalogue","",333000,690000,5900,0,0,0,1,0,0,0,"",null,null);
        var companion=new SystemModel.Body("b","B","star","bary","catalogue","",300000,680000,5800,0,0,0,2,0,0,0,"",null,null);
        var solid=new SystemModel.Body("p","P","planet","a","generated","",1,6371,0,0,0,0,0,.3,.25,10,"",orbit,null);
        var world=new SystemModel.World(42,"a","world","p",false,List.of(),List.of(primary,companion,solid));
        var frozen=SystemModel.referenceTemperatures(world,null);
        assertEquals(278.3299*pow(3*.75,.25)+10,frozen.get("p"),1e-9);
        assertEquals(1,frozen.size());
    }
    @Test void commonSurfaceHandlesPolesWrappingVacuumAndDisabledGames(){
        var cfg=new Seeing.Config(15,1.5,.4,null,ObservationRules.thermal(null));
        var world=game(9731,1,cfg);
        assertEquals(sample(world,90,160),sample(world,90,-60));
        assertEquals(sample(world,-43,180),sample(world,-43,-180));
        assertEquals(sample(world,-43,45),sample(world,-43,405));
        assertEquals(sample(world,89.999999,0),sample(world,89.999999,160),1e-5);
        assertEquals(0,sample(game(9731,.01,cfg),36,160));
        assertEquals(2,sample(game(9731,1,new Seeing.Config(5,2,0,null,ObservationRules.thermal(null))),36,160));
        assertNull(Seeing.at(game(9731,1,null),new ObservationWorld.Coordinates(0,0)));
    }
    @Test void angularCorrelationLengthControlsTheLogField(){
        var seeds=new Random(27);
        for(double length:new double[]{3,45}){
            var cfg=new Seeing.Config(length,1.5,.4,null,ObservationRules.thermal(null));
            double variance=0,covariance=0,near=0,mean=0;
            int count=1200;
            for(int i=0;i<count;i++){
                var game=game(seeds.nextLong(),1,cfg);
                double a=log(sample(game,0,0)/cfg.medianArcsec())/cfg.logScatter();
                double b=log(sample(game,0,length)/cfg.medianArcsec())/cfg.logScatter();
                double c=log(sample(game,0,length/10)/cfg.medianArcsec())/cfg.logScatter();
                variance+=a*a;covariance+=a*b;near+=a*c;mean+=a;
            }
            assertEquals(0,mean/count,.1);
            assertEquals(1,variance/count,.12);
            assertEquals(exp(-1),covariance/variance,.08);
            assertTrue(near/variance>.95);
        }
    }
    @Test void filmMapUsesTheObservedSurfaceAndPreservesConstantAndAbsentFields(){
        var cfg=new Seeing.Config(15,1.5,.4,null,ObservationRules.thermal(null));
        var world=game(9731,1,cfg);
        var map=Seeing.surfaceMap(world);
        assertTrue(map.minimum()>0 && map.maximum()>map.minimum());
        assertEquals(map.width()*map.height(),map.levels().length);
        for(int y:new int[]{0,83,179,map.height()-1}){
            for(int x:new int[]{0,124,411,map.width()-1}){
                double value=sample(world,90-(y+.5)*180/map.height(),-180+(x+.5)*360/map.width());
                int level=Byte.toUnsignedInt(map.levels()[y*map.width()+x]);
                assertEquals(255*log(value/map.minimum())/log(map.maximum()/map.minimum()),level,.500001);
            }
        }
        assertNull(Seeing.surfaceMap(game(9731,1,null)));
        var vacuum=Seeing.surfaceMap(game(9731,.01,cfg));
        assertEquals(0,vacuum.minimum());assertEquals(0,vacuum.maximum());
        var uniform=Seeing.surfaceMap(game(9731,1,new Seeing.Config(15,2,0,null,ObservationRules.thermal(null))));
        assertEquals(2,uniform.minimum());assertEquals(2,uniform.maximum());
    }
    @Test void seeingWidensTheImageAndChangesTheFiveSigmaDepthConsistently(){
        double width=Seeing.widthFactor(2d,1);
        assertEquals(1,Seeing.widthFactor(0d,16));assertEquals(1,Seeing.widthFactor(null,1));
        assertTrue(width>1);assertTrue(Seeing.widthFactor(2d,16)>width);
        var vacuum=new CatalogDetector(true,1,60,1);
        var air=new CatalogDetector(true,1,60,width);
        assertTrue(air.sigma(.1)>vacuum.sigma(.1));
        assertTrue(air.limitingMagnitude()<vacuum.limitingMagnitude());
        double flux=Bands.flux(air.limitingMagnitude()-CatalogDetector.REFERENCE_MAG);
        assertEquals(5,flux/air.sigma(flux),1e-10);
    }
}
