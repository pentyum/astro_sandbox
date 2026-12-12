package moe.pentyum.evernight.agent.astro;

import java.util.List;
import java.math.BigDecimal;
import com.fasterxml.jackson.annotation.JsonInclude;
import moe.pentyum.evernight.agent.astro.CatalogDetector.Band;

/** Public measurements and private source identities have distinct wire representations. */
final class Measurement {
    private Measurement(){}
    record Numbered(CatalogNumber number,double az_deg,double alt_deg,Double mag_g,Double mag_bp,Double mag_rp,Double mag_v,
                    Double angular_diameter_arcsec,Double illuminated_fraction,String spectral_type,Double radial_velocity_kms){
        static Numbered measured(CatalogNumber number,Sky.Row row,Band band,double magnitude,double sigma,boolean portable,java.util.random.RandomGenerator rng){
            var position=AstrometricNoise.sample(row.az_deg(),row.alt_deg(),sigma,rng);
            return new Numbered(number,position.az(),position.alt(),
                    band==Band.G?magnitude:null,band==Band.BP?magnitude:null,band==Band.RP?magnitude:null,band==Band.V?magnitude:null,
                    portable?null:row.angular_diameter_arcsec(),portable?null:row.illuminated_fraction(),portable?null:row.spectral_type(),portable?null:row.radial_velocity_kms());
        }
    }
    record Image(int width,int height,double pixelScaleArcsec,double psfFwhmPixels,
                 double zeroJy,double jyPerElectron,double readNoiseElectrons,int fullWellElectrons,
                 int saturatedPixels,int bytes,String sha256){}
    record Capture(String frame,int step,double t_seconds,Double station_lat_deg,Double station_lon_deg,
                   double az,double alt,double radius,Double mag,
                   @JsonInclude(JsonInclude.Include.NON_NULL) Integer count,
                   @JsonInclude(JsonInclude.Include.NON_NULL) List<Numbered> sources,
                   ObservationWorld.Movement movement_mode,Band band,BigDecimal exposureSeconds,Double limitingMag,
                   @JsonInclude(JsonInclude.Include.NON_NULL) Integer round, @JsonInclude(JsonInclude.Include.NON_NULL) Double positionSigmaArcsec,
                   @JsonInclude(JsonInclude.Include.NON_NULL) Double seeingArcsec,
                   @JsonInclude(JsonInclude.Include.NON_NULL) Double fieldWidthDeg,
                   @JsonInclude(JsonInclude.Include.NON_NULL) Image image){}
    record Details(Double mag_bp,Double mag_rp,Double mag_v,String spectral_type,Double radial_velocity_kms,
                   Double angular_diameter_arcsec,Double illuminated_fraction){}
    record Truth(double az,double alt,double mag,String name,String ref,CatalogNumber number,Details details,
                 @JsonInclude(JsonInclude.Include.NON_NULL) String starLabel){
        Truth labelled(SystemModel.World world){
            String label=TargetIndex.brightStarLabel(name,mag);
            if(label==null)return this;
            boolean star=ref.startsWith("star:") || world.bodies().stream().anyMatch(b->b.star() && ref.equals("body:"+b.key()));
            return star ? new Truth(az,alt,mag,name,ref,number,details,label) : this;
        }
        static Truth from(Sky.Row row,String name,String ref,CatalogNumber number){
            return new Truth(row.az_deg(),row.alt_deg(),row.mag_g(),name,ref,number,
                    new Details(row.mag_bp(),row.mag_rp(),row.mag_v(),row.spectral_type(),row.radial_velocity_kms(),
                            row.angular_diameter_arcsec(),row.illuminated_fraction()),null);
        }
    }
}
