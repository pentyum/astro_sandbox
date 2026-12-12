package moe.pentyum.evernight.agent.astro;

import java.util.List;
import java.math.BigDecimal;
import com.fasterxml.jackson.annotation.JsonInclude;
import moe.pentyum.evernight.agent.astro.CatalogDetector.Band;
import moe.pentyum.evernight.agent.astro.Measurement.Capture;

/** Persisted journal events and wire formats shared by API, replay and competitive rooms. */
final class RunProtocol {
    private RunProtocol(){}
    record Citation(Integer step,CatalogNumber number){}
    record Action(String type,String thought,String reason,String text,Double t,Double lat,Double lon,
                  Double az,Double alt,Double radius,Double mag,List<Citation> references,
                  @JsonInclude(JsonInclude.Include.NON_NULL) ObservationWorld.SurfaceMove move,
                  @JsonInclude(JsonInclude.Include.NON_NULL) Band band,
                  @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal exposureSeconds,
                  @JsonInclude(JsonInclude.Include.NON_NULL) Integer siteId,@JsonInclude(JsonInclude.Include.NON_NULL) String telescope,
                  @JsonInclude(JsonInclude.Include.NON_NULL) Integer surveyStep) implements ObservatoryBusiness.Order {}
    record Reference(int step,CatalogNumber number,String ref,String name,double az,double alt,double t,List<String> mentions){}
    record Event(int step,String type,String thought,String reason,String text,double t,double lat,double lon,
                 double az,double alt,double radius,Double mag,int count,List<Reference> references,String recordedAt,String sourceIp,Boolean siteHidden,ObservationWorld.SurfaceMove move,Band band,BigDecimal exposureSeconds,
                 @JsonInclude(JsonInclude.Include.NON_NULL) ObservatoryBusiness.Charge charge,
                 @JsonInclude(JsonInclude.Include.NON_NULL) Double seeingArcsec,
                   @JsonInclude(JsonInclude.Include.NON_NULL) Double fieldWidthDeg){}
    record Reply(int step,String type,String status,Capture observation,BigDecimal totalExposureSeconds,Double elapsedObservationSeconds,
                 @JsonInclude(JsonInclude.Include.NON_NULL) ObservatoryBusiness.Charge charge,
                 @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal totalSpent){
    }
}
