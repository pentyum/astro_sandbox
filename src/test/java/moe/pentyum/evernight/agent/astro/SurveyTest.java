package moe.pentyum.evernight.agent.astro;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static org.junit.jupiter.api.Assertions.*;

class SurveyTest {
    private final JsonMapper json=JsonMapper.builder().build();

    @Test void squareIncludesCornersAndExcludesRaysPastEachSide(){
        var site=new SystemModel.Site(null,Vec.Y,Vec.X,Vec.Z);
        for(double alt:new double[]{-90,0,57,90}){
            var field=Sky.square(site,359,alt,60);
            var aim=Sky.pointing(site,359,alt);
            var right=Sky.pointing(site,89,0);
            var up=Sky.pointing(site,359,alt+90);
            double edge=Math.tan(Math.toRadians(30));
            assertTrue(field.accept(aim));
            assertFalse(field.accept(aim.mul(-1)));
            for(int x:new int[]{-1,1})for(int y:new int[]{-1,1}){
                var corner=aim.add(right.mul(x*edge)).add(up.mul(y*edge)).unit();
                assertTrue(field.accept(corner));
                assertFalse(Sky.cone(site,359,alt,30).accept(corner));
                assertFalse(field.accept(aim.add(right.mul(x*(edge+.0001))).unit()));
                assertFalse(field.accept(aim.add(up.mul(y*(edge+.0001))).unit()));
            }
        }
    }

    private ObservationWorld.StationRule rule(ObjectNode config){
        var input=json.createObjectNode().put("gameMode","management");
        input.set("management",config);
        return ObservationRules.startingAt(json.treeToValue(input,GameOptions.class),0,0);
    }

    @Test void newSurveyDoesNotInheritThePreviousRadiusOrAcceptWiderRequests(){
        var config=(ObjectNode)json.valueToTree(ObservatoryBusiness.DEFAULT);
        config.remove("surveyFieldWidthDeg");
        config.remove("surveyApertureMm");
        var rule=rule(config);
        var action=json.readValue("{\"type\":\"observation\"}",RunProtocol.Action.class);
        var plan=ObservatoryBusiness.plan(rule,ObservatoryBusiness.State.initial(rule),BigDecimal.ZERO,
                StepKind.OBSERVATION,action,1,Ellipsoid.sphere(6371),null);
        assertEquals(.16,plan.lightFactor(),1e-12);
        assertEquals(60,plan.exposure().doubleValue());
        double width=Seeing.widthFactor(1.5,plan.lightFactor());
        var detector=new CatalogDetector(true,rule.fluxNoisePercent()*plan.noiseFactor(),
                plan.exposure().doubleValue()*plan.lightFactor(),width);
        assertEquals(1.968,detector.limitingMagnitude(),.001);
        var history=new ObservationHistory(null,json);
        var last=json.readValue("""
                {"step":1,"type":"observation","t":0,"lat":0,"lon":0,"count":0,"radius":3,"az":25,"alt":70,"mag":8}
                """,RunProtocol.Event.class);
        var pointing=history.pointing("test",action,last,rule,List.of(),null);
        assertEquals(30,pointing.radius());
        assertEquals(60,pointing.fieldWidthDeg());
        assertEquals(25,pointing.az());
        for(double radius:new double[]{1,31,180}){
            var invalid=json.readValue("{\"type\":\"observation\",\"radius\":"+radius+"}",RunProtocol.Action.class);
            assertThrows(ResponseStatusException.class,()->history.pointing("test",invalid,last,rule,List.of(),null));
        }
    }

    @Test void fixedFieldsAreResolvedFromTheActualInstrument(){
        var management=rule((ObjectNode)json.valueToTree(ObservatoryBusiness.DEFAULT));
        var classic=new ObservationWorld.StationRule(true,0,0,false);
        var history=new ObservationHistory(null,json);
        var action=json.readValue("{\"type\":\"observation\"}",RunProtocol.Action.class);
        var previous=json.readValue("""
                {"step":1,"type":"observation","t":0,"lat":0,"lon":0,"count":0,"radius":30,"fieldWidthDeg":60,"az":25,"alt":70,"mag":8}
                """,RunProtocol.Event.class);
        assertEquals(2d,history.pointing("test",action,previous,classic,List.of(),null).fieldWidthDeg());
        for(var entry:java.util.Map.of("wide",3d,"standard",1.5,"deep",1d).entrySet()){
            var pointing=history.pointing("test",action,previous,management,List.of(),entry.getKey());
            assertEquals(entry.getValue(),pointing.fieldWidthDeg());
            assertEquals(entry.getValue()/2,pointing.radius());
            assertEquals(25,pointing.az());
        }
        var invalid=json.readValue("{\"type\":\"observation\",\"radius\":180}",RunProtocol.Action.class);
        assertThrows(ResponseStatusException.class,()->history.pointing("test",invalid,null,classic,List.of(),null));
        assertThrows(ResponseStatusException.class,()->history.pointing("test",invalid,null,management,List.of(),"deep"));
    }

    @Test void noImplicitMagnitudeFilterOrInfiniteWireValues(){
        var history=new ObservationHistory(null,json);
        var noNoise=ObservationRules.startingAt(json.readValue("{\"fluxNoisePercent\":0}",GameOptions.class),0,0);
        assertNull(noNoise.forAgent().limitingMag());
        assertFalse(json.writeValueAsString(noNoise.forAgent()).contains("Infinity"));
        var auto=json.readValue("{\"type\":\"observation\"}",RunProtocol.Action.class);
        assertNull(history.pointing("test",auto,null,noNoise,List.of(),null).mag());
        var selected=json.readValue("{\"type\":\"observation\",\"mag\":16}",RunProtocol.Action.class);
        assertEquals(16d,history.pointing("test",selected,null,noNoise,List.of(),null).mag());
        var old=(ObjectNode)json.valueToTree(noNoise);
        old.remove("classicFieldWidthDeg");
        var legacy=json.treeToValue(old,ObservationWorld.StationRule.class);
        assertEquals(8d,history.pointing("test",auto,null,legacy,List.of(),null).mag());
        assertThrows(ResponseStatusException.class,()->history.pointing("test",selected,null,legacy,List.of(),null));
    }

    @Test void newGameCannotBypassTheSurveyLimitByOmittingTheNewField(){
        var config=(ObjectNode)json.valueToTree(ObservatoryBusiness.DEFAULT);
        config.put("surveyMaxSeconds",60.001);
        for(boolean legacyFormat:new boolean[]{false,true}){
            if(legacyFormat)config.remove("surveyFieldWidthDeg");
            var error=assertThrows(tools.jackson.databind.exc.ValueInstantiationException.class,()->rule(config));
            assertInstanceOf(ResponseStatusException.class,error.getCause());
        }
        assertEquals(5,rule(config.put("surveyMaxSeconds",5)).management().surveyMaxSeconds());
        assertThrows(ResponseStatusException.class,()->rule(config.put("surveyFieldWidthDeg",120)));
    }
}
