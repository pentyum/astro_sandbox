package moe.pentyum.evernight.agent.astro;

import java.util.List;
import java.math.BigDecimal;

final class Actions {
    private Actions(){}
    static RunProtocol.Action create(String type,String thought,String reason,String text,
            Double time,Double latitude,Double longitude,Double az,Double alt,Double radius,Double magnitude,
            List<RunProtocol.Citation> references,ObservationWorld.SurfaceMove move,CatalogDetector.Band band,BigDecimal duration){
        return new RunProtocol.Action(type,thought,reason,text,time,latitude,longitude,az,alt,radius,magnitude,
                references,move,band,duration,null,null,null);
    }
}
