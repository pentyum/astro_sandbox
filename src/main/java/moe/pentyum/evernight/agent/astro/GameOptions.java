package moe.pentyum.evernight.agent.astro;

/** Flat wire format for existing clients. Resolve it into landing, station and seeing rules at entry. */
record GameOptions(
        String area,String target,Boolean realOnly,String host,Boolean timeForwardOnly,
        ObservationWorld.Movement movementMode,Boolean revealStartCoordinates,Boolean allowDaylightObservation,
        Boolean photometricNoise,Double fluxNoisePercent,Landings.LandingId landing,
        Boolean allowWebSearch,Boolean revealLandingScope,String gameMode,
        Boolean astrometricNoise,Double astrometrySigmaArcsec,ObservatoryBusiness.Config management,
        Boolean seeingEnabled,Double seeingCorrelationDeg,Double seeingMedianArcsec,Double seeingLogScatter,
        Double seeingTemperatureFactor,Double seeingMaxEscapeFluxPpm,String observationMode){
    GameOptions(String area,String target,Boolean realOnly,String host,ObservationWorld.Movement movement,Boolean forward){
        this(area,target,realOnly,host,forward,movement,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null);
    }
    Seeing.Config seeingConfig(){
        return new Seeing.Config(ObservationRules.SEEING_LENGTH.resolve(seeingCorrelationDeg),
                ObservationRules.SEEING_MEDIAN.resolve(seeingMedianArcsec),
                ObservationRules.SEEING_SCATTER.resolve(seeingLogScatter),null,ObservationRules.thermal(this));
    }
}
