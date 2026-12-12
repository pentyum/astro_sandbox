package moe.pentyum.evernight.agent.astro;

import java.math.BigDecimal;
import java.util.*;
import static moe.pentyum.evernight.agent.astro.ObservatoryBusiness.*;
import static moe.pentyum.evernight.agent.astro.PvpStore.*;

/** Balance includes settled rental income, while totalSpent remains gross expenditure. */
final class PvpLedger {
    private PvpLedger(){}
    private static BigDecimal held(Room r,String actor){
        return r.bookings.stream().filter(b->b.actor().equals(actor)).map(b->b.plan().charge().cost().add(b.rent())).reduce(BigDecimal.ZERO,BigDecimal::add);
    }
    static BigDecimal committed(Room r,String actor){
        var p=r.players.get(actor);return p.spent.subtract(p.income).add(held(r,actor));
    }
    static Charge charge(Plan base,Player p,BigDecimal rent,Config cfg,boolean rented){
        var c=base.charge();BigDecimal total=c.cost().add(rent),spent=p.spent.add(total);
        return new Charge(rented?"rented_exposure":c.activity(),c.siteId(),c.telescope(),total,cfg.remaining(spent.subtract(p.income)),spent,c.surveyStep());
    }
    static Map<String,Object> finances(Room r,String actor,Config cfg){
        var p=r.players.get(actor);BigDecimal reserved=held(r,actor);
        var m=new LinkedHashMap<String,Object>(Map.of("totalSpent",p.spent,"rentPaid",p.rentPaid,"rentIncome",p.income,
                "instrumentAndFacilityCost",p.spent.subtract(p.rentPaid),"leasedSeconds",p.leasedSeconds,"reserved",reserved));
        m.put("available",cfg.remaining(committed(r,actor)));return m;
    }
}
