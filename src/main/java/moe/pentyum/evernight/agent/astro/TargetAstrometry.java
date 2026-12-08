package moe.pentyum.evernight.agent.astro;

import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

/** Private observer-relative measurements, in the inertial Galactic tangent plane. */
record TargetAstrometry(Double distance_pc, Double radial_velocity_kms, Double pm_l_cosb_masyr,
                        Double pm_b_masyr, Double absolute_g_ab, String absolute_kind, Double catalogue_radial_velocity_kms) {
    TargetAstrometry withCatalogueVelocity(Stars.Star s){
        return new TargetAstrometry(distance_pc,radial_velocity_kms,pm_l_cosb_masyr,pm_b_masyr,absolute_g_ab,absolute_kind,
                Double.isFinite(s.radial)?s.radial:null);
    }
    // ESA GDR3 photometric calibration, Gaia G zero points in AB and VEGAMAG.
    static final double G_AB_OFFSET=25.8010446445-25.6873668671;

    static TargetAstrometry project(Vec unit, Double pc, Double radial, Vec angularVelocity,
                                    Double absolute, String kind) {
        double xy=hypot(unit.x(),unit.y());
        Double longitude=null,latitude=null;
        if(angularVelocity!=null&&xy>1e-14){
            Vec east=new Vec(-unit.y()/xy,unit.x()/xy,0);
            longitude=angularVelocity.dot(east)*YEAR/MAS;
            latitude=angularVelocity.dot(unit.cross(east))*YEAR/MAS;
        }
        return new TargetAstrometry(pc,radial,longitude,latitude,absolute,kind,null);
    }
    static TargetAstrometry local(SystemModel.Body body,Vec offsetKm,Vec relativeVelocity,double solarAbsG){
        double km=offsetKm.len();Vec unit=offsetKm.unit();
        // H in Gaia G: full phase at unit solar illumination and unit observer distance.
        Double absolute=body.star()?Double.valueOf(body.absG()+G_AB_OFFSET):null;
        if(!body.star()&&body.albedo()>0)
            absolute=solarAbsG+G_AB_OFFSET+5*log10(AU_KM/(10*PC_KM))
                    +Bands.mag(body.albedo()*pow(body.radiusKm()/AU_KM,2));
        return project(unit,km/PC_KM,relativeVelocity.dot(unit),relativeVelocity.mul(1/km),
                absolute,body.star()?"M":"H");
    }
}
