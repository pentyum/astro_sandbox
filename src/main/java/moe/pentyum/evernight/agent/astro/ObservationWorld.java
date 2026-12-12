package moe.pentyum.evernight.agent.astro;

import java.util.Map;
import moe.pentyum.evernight.agent.astro.SystemModel.World;

/** Immutable inputs to a measurement. Only AgentRule is visible to an agent. */
final class ObservationWorld {
    private ObservationWorld(){}
    static final double CLASSIC_FIELD_WIDTH_DEG=2;
    static final double LEGACY_MAX_MAG=8;
    static boolean legacyCatalogue(ObservatoryBusiness.Config management,Double classicWidth){
        // All pre-square snapshots used the original all-sky selection policy.
        return management==null?classicWidth==null:management.surveyFieldWidthDeg()==null;
    }
    record Coordinates(double lat, double lon) {}
    enum Mode { catalog, image }
    enum Movement { fixed, surface, coordinates }
    record SurfaceMove(Double bearingDeg, Double distanceKm) {
        Coordinates destination(Coordinates from,Ellipsoid shape){
            if(bearingDeg==null || distanceKm==null)
                throw Validation.bad("地表移动需要同时给出方位角 bearingDeg 和距离 distanceKm");
            Validation.finite(bearingDeg,"移动方位角");
            Validation.range(distanceKm,0,Double.MAX_VALUE,"移动距离（km）");
            var track=SurfaceTrack.directed(shape,from,bearingDeg);
            double phase=track.phase(distanceKm);
            return phase==0?from:track.site(phase);
        }
    }
    record AgentRule(Movement movementMode,boolean revealStartCoordinates,Double lat,Double lon,boolean timeForwardOnly,
                     boolean allowDaylightObservation,boolean photometricNoise,double fluxNoisePercent,boolean allowWebSearch,
                     boolean revealLandingScope,@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                     Landings.LandingScope landingScope, boolean astrometricNoise,double astrometrySigmaArcsec,ObservatoryBusiness.Config management,Seeing.Config seeing,Double daylightThreshold,
                     @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Double classicFieldWidthDeg, Mode observationMode){
        @com.fasterxml.jackson.annotation.JsonProperty public String gameMode(){return management==null?"classic":"management";}
        @com.fasterxml.jackson.annotation.JsonProperty
        public Double limitingMag(){
            return CatalogDetector.reportedDepth(CatalogDetector.limitingMagnitude(fluxNoisePercent),
                    legacyCatalogue(management,classicFieldWidthDeg));
        }
    }
    record StationRule(Movement movementMode,double lat,double lon,boolean timeForwardOnly,boolean revealStartCoordinates,
                       boolean allowDaylightObservation,boolean photometricNoise,double fluxNoisePercent,boolean allowWebSearch,boolean revealLandingScope,Landings.LandingScope landingScope,
                       boolean astrometricNoise,double astrometrySigmaArcsec,ObservatoryBusiness.Config management,Seeing.Config seeing,Double daylightThreshold,
                       @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Double classicFieldWidthDeg, Mode observationMode) {
        StationRule {
            if(observationMode==null)observationMode=Mode.catalog;
        }
        boolean imaging(){return observationMode==Mode.image;}
        @com.fasterxml.jackson.annotation.JsonProperty(access=com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public String gameMode(){return management==null?"classic":"management";}
        StationRule(Movement mode,double lat,double lon,boolean forward,boolean reveal,boolean daylight,boolean noise,double sigma,
                    boolean web,boolean disclose,Landings.LandingScope scope,boolean astrometric,double positionSigma,
                    ObservatoryBusiness.Config management,Seeing.Config seeing){
            this(mode,lat,lon,forward,reveal,daylight,noise,sigma,web,disclose,scope,astrometric,positionSigma,management,seeing,SurfaceDaylight.THRESHOLD,management==null?CLASSIC_FIELD_WIDTH_DEG:null,Mode.catalog);
        }
        StationRule(Movement mode,double lat,double lon,boolean forward,boolean reveal,boolean daylight,boolean noise,double sigma){
            this(mode,lat,lon,forward,reveal,daylight,noise,sigma,true,false,null,false,0,null,null);
        }
        StationRule(Movement mode,double lat,double lon,boolean timeForwardOnly,boolean revealStartCoordinates,boolean allowDaylightObservation){
            this(mode,lat,lon,timeForwardOnly,revealStartCoordinates,allowDaylightObservation,false,ObservationRules.FLUX_SIGMA.defaultValue());
        }
        StationRule(boolean allow,double lat,double lon,boolean timeForwardOnly){
            this(allow?Movement.coordinates:Movement.fixed,lat,lon,timeForwardOnly,true,false);
        }
        boolean allowStationMove(){return movementMode!=Movement.fixed;}
        StationRule forNewMatch(){
            var model=seeing;
            if(model!=null && model.thermal()==null)
                model=new Seeing.Config(model.correlationDeg(),model.medianArcsec(),model.logScatter(),null,ObservationRules.thermal(null));
            if(management==null && model==seeing && daylightThreshold!=null && classicFieldWidthDeg!=null)return this;
            return new StationRule(management==null?movementMode:Movement.surface,lat,lon,management!=null||timeForwardOnly,
                    management==null&&revealStartCoordinates,management==null&&allowDaylightObservation,photometricNoise,fluxNoisePercent,
                    allowWebSearch,revealLandingScope,landingScope,astrometricNoise,astrometrySigmaArcsec,management==null?null:management.forNewMatch(),model,SurfaceDaylight.THRESHOLD,management==null?CLASSIC_FIELD_WIDTH_DEG:null,observationMode);
        }
        AgentRule forAgent(){
            return new AgentRule(movementMode,revealStartCoordinates,revealStartCoordinates?lat:null,revealStartCoordinates?lon:null,
                    timeForwardOnly,allowDaylightObservation,photometricNoise,fluxNoisePercent,allowWebSearch,
                    revealLandingScope && landingScope!=null,revealLandingScope?landingScope:null,astrometricNoise,astrometrySigmaArcsec,management,seeing,daylightThreshold,classicFieldWidthDeg,observationMode);
        }
        StationRule forRevisedWorld(World revised){
            if(landingScope==null)return this;
            boolean applies=landingScope.includes(revised.solar(),revised.station().kind(),revised.station().real());
            if(applies&&Boolean.TRUE.equals(landingScope.catalogueStarsOnly())&&Boolean.TRUE.equals(landingScope.earthExcluded()))return this;
            var scope=applies?new Landings.LandingScope(landingScope.area(),landingScope.target(),landingScope.realOnly()):
                    new Landings.LandingScope(null,null,false);
            return new StationRule(movementMode,lat,lon,timeForwardOnly,revealStartCoordinates,allowDaylightObservation,
                    photometricNoise,fluxNoisePercent,allowWebSearch,revealLandingScope,scope,astrometricNoise,astrometrySigmaArcsec,management,seeing,daylightThreshold,classicFieldWidthDeg,observationMode);
        }
        Coordinates nextSite(Coordinates previous,boolean hidden,Double latitude,Double longitude,SurfaceMove move,Ellipsoid shape){
            if(move!=null){
                if(movementMode!=Movement.surface||latitude!=null||longitude!=null)
                    throw Validation.bad("仅按地表距离移动时可使用 move，且不能同时指定 lat 或 lon");
                return move.destination(previous,shape);
            }
            if(latitude==null&&longitude==null)return previous;
            if(movementMode==Movement.surface || movementMode==Movement.fixed&&hidden)
                throw Validation.bad("本局移动规则不接受经纬度");
            if(hidden&&(latitude==null||longitude==null))
                throw Validation.bad("指定新站点时须同时给出 lat 和 lon");
            return resolve(latitude==null?previous.lat():latitude,longitude==null?previous.lon():longitude);
        }
        Coordinates resolve(Double requestedLat, Double requestedLon) {
            double latitude = requestedLat == null ? lat : requestedLat;
            double longitude = requestedLon == null ? lon : requestedLon;
            Validation.range(latitude, -90, 90, "站点纬度");
            Validation.finite(longitude, "站点东经");
            if (!allowStationMove()) {
                if (Math.abs(latitude-lat)>1e-9 || Math.abs(Math.IEEEremainder(longitude-lon, 360))>1e-9)
                    throw Validation.bad("本局站点已固定，请使用开局的经纬度。");
                return new Coordinates(lat, lon);
            }
            return new Coordinates(latitude, longitude);
        }
    }
    record Game(World world, StationRule rule,String gameVersion,Map<String,Double> referenceTemperaturesK) {
        Game(World world,StationRule rule){this(world,rule,null,Map.of());}
    }
}
