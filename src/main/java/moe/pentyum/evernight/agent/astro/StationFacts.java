package moe.pentyum.evernight.agent.astro;

import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.SystemModel.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

/** Instantaneous secular rates give mean calendar periods for the session's fixed Kepler ellipses. */
record StationFacts(String orbitCentre,String yearCarrier,String yearCentre,boolean multipleStars,
        double gravityMs2,double escapeKms,double densityGcm3,double obliquityDeg,
        String spinDirection,double siderealYearDays,Double tropicalYearDays,String seasonalStatus,
        Double meanSolarDayDays,String solarDayStatus) {

    static StationFacts at(World world, Stars.Star host, double t) {
        Body body=world.station();
        Body carrier=body.kind().equals("moon")?world.body(body.parent()):body;
        Orbit year=carrier.orbit();
        Vec normal=orient(Z,year,frame(year,host)).unit();
        PoleFrame frame=poleFrame(body,t,host);
        Vec pole=frame.axis().unit().mul(signum(body.spin().days()));
        Vec drift=frame.frameVelocity().mul(DAY/(2*PI)); // revolutions per SI day
        double cosTilt=clamp(normal.dot(pole),-1,1);
        Vec node=normal.cross(pole);
        boolean hasEquinox=node.len()>1e-10;
        double equinoxRate=hasEquinox?normal.dot(pole.cross(drift.cross(pole)))/node.dot(node):0;
        double annualRate=1/year.periodDays(),seasonRate=annualRate-equinoxRate;
        Double tropical=hasEquinox?periodFromRate(seasonRate,annualRate,equinoxRate):null;
        // Spin in the moving equinox frame, minus the mean Sun's signed winding in that frame.
        double meridianRate=1/abs(body.spin().days())+drift.dot(pole)-equinoxRate*cosTilt;
        double solarRate=meridianRate-signum(cosTilt)*seasonRate;
        boolean polar=abs(cosTilt)<1e-10;
        Double solar=polar?null:periodFromRate(solarRate,meridianRate,seasonRate);
        double radius=body.surface().volumeRadius(),gm=GM_EARTH*body.massEarth();
        return new StationFacts(centre(world,body.parent()),carrier.name(),centre(world,carrier.parent()),
                world.bodies().stream().filter(Body::star).count()>1,
                gm/(radius*radius)*1000,body.escapeKms(),body.massEarth()*5.9722e24/(4*PI/3*pow(radius,3)*1e12),
                toDegrees(atan2(node.len(),cosTilt)),polar?"极轴横置":cosTilt>0?"顺行":"逆行",
                year.periodDays(),tropical,!hasEquinox?"无唯一春分点":tropical==null?"无有限回归周期":"",
                solar,polar?"极轴横置，无唯一平均值":solar==null?"同步，无有限平太阳日":"");
    }
    private static String centre(World w,String key){return key.equals("bary")?"恒星系质心":w.body(key).name();}
    private static Double periodFromRate(double rate,double a,double b){
        if(abs(rate)<=32*ulp(max(abs(a),abs(b))))return null;
        return 1/abs(rate);
    }
}
