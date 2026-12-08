package moe.pentyum.evernight.agent.astro;

import java.util.List;
import static moe.pentyum.evernight.agent.astro.Photometry.ObjectAt;
import static moe.pentyum.evernight.agent.astro.SystemModel.Body;

/** Daylight requires a positive area of at least one host photosphere above the local horizon. */
final class Daylight {
    static boolean at(Vec observer,Vec up,Vec velocity,Body station,List<ObjectAt> bodies){
        for(var source:bodies)
            if(source.body().star() && source.body().luminosity()>0 && source.body()!=station && starVisible(observer,up,velocity,station,bodies,source))return true;
        return false;
    }
    static boolean starVisible(Vec observer,Vec up,Vec velocity,Body station,List<ObjectAt> bodies,ObjectAt source){
        return Occultation.region(observer,source.p(),source.body().radiusKm(),bodies,source.body(),station,
                Occultation.Horizon.at(up,velocity)).exposed();
    }
    static double fraction(Vec observer,Vec up,Vec velocity,Body station,List<ObjectAt> bodies,ObjectAt source){
        return Occultation.visible(observer,source.p(),source.body().radiusKm(),bodies,source.body(),station,Occultation.Horizon.at(up,velocity));
    }
}
