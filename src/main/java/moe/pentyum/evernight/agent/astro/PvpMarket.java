package moe.pentyum.evernight.agent.astro;

import java.math.BigDecimal;
import java.util.*;
import static moe.pentyum.evernight.agent.astro.ObservatoryBusiness.*;
import static moe.pentyum.evernight.agent.astro.PvpStore.*;
import moe.pentyum.evernight.agent.astro.PvpStore.Order;
import moe.pentyum.evernight.agent.astro.RunProtocol.Action;
import static moe.pentyum.evernight.agent.astro.PvpLedger.committed;
import static moe.pentyum.evernight.agent.astro.Validation.bad;

/** Operates on the room locked by the batch coordinator. */
final class PvpMarket {
    private final RunJournal journal;
    private final PvpStore store;

    PvpMarket(RunJournal journal,PvpStore store){
        this.journal=journal;
        this.store=store;
    }

    private static void within(double t,double from,Config cfg){
        if(!Double.isFinite(t)||t<from||t>cfg.matchDurationSeconds())throw bad("时刻须在当前公共时刻与比赛截止时刻之间");
    }
    static void future(double t,double now,Config cfg){within(t,now,cfg);if(t<=now)throw bad("预约或唤醒时刻须晚于当前时刻");}
    static Player participant(Room r,String id){
        var p=id==null?null:r.players.get(id);if(p==null)throw bad("本局没有该参赛者");return p;
    }
    private record Instrument(String owner,int localId,Site site){}
    private Instrument instrument(Room r,String key,ObservationWorld.Game g){
        if(key==null)throw bad("缺少市场台址编号");
        String[] fields=key.split("/",-1);
        if(fields.length!=2||!fields[1].matches("[1-9][0-9]{0,8}"))throw bad("台址编号须为 参赛者UUID/站号");
        participant(r,fields[0]);int id=Integer.parseInt(fields[1]);
        return new Instrument(fields[0],id,journal.businessState(fields[0],g.rule()).site(id));
    }
    private static void price(BigDecimal p){
        if(p==null||p.signum()<0||p.scale()>2||p.compareTo(BigDecimal.valueOf(1000000000))>0)throw bad("价格须为非负数，最多两位小数且不超过十亿");
    }
    private static Terms merge(Terms a,Terms b){
        if(a==null)return b;if(b==null)return a;
        return new Terms(b.start()!=null?b.start():a.start(),b.seconds()!=null?b.seconds():a.seconds(),b.az()!=null?b.az():a.az(),
                b.alt()!=null?b.alt():a.alt(),b.radius()!=null?b.radius():a.radius(),b.band()!=null?b.band():a.band());
    }
    private static void validate(Terms t,Room r,Config cfg,Telescope scope){
        if(t==null)return;
        if(t.start()!=null)future(t.start(),r.now,cfg);
        if(t.seconds()!=null){Exposure.duration(t.seconds());if(t.start()!=null)within(shutterEnd(t.start(),t.seconds()),t.start(),cfg);}
        if(t.az()!=null)Validation.finite(t.az(),"方位角");
        if(t.alt()!=null)Validation.range(t.alt(),-90,90,"高度角");
        scope.validateRadius(t.radius());
    }
    void trade(Room r,ObservationWorld.Game g,Order o,Set<String> next){
        Command c=o.command();String actor=o.actor(),type=c.type();Config cfg=g.rule().management();
        if(c.text()!=null && c.text().length()>5000)throw bad("说明最多 5000 字");
        if(type.equals("request")){
            Instrument target=instrument(r,c.site(),g);
            if(target.owner.equals(actor)||r.players.get(target.owner).finished)throw bad("只能租用其他参赛者的台址");
            if(c.price()!=null)price(c.price());
            validate(c.terms(),r,cfg,cfg.instrument(target.site.telescope()));
            var lease=new Lease(o.id(),actor,target.owner,c.site(),c.terms(),c.price(),null,null,"requested",null,null,0);
            r.leases.put(lease.id(),lease);tradeEvent(r,o,lease,target.owner,next);return;
        }
        Lease old=r.leases.get(c.lease());
        if(old==null)throw bad("没有可操作的申请或报价");
        boolean responding=type.equals("quote")||type.equals("reject");
        if(!actor.equals(responding?old.owner():old.tenant()))throw bad("没有处理该租用订单的权限");
        if(r.players.get(old.owner()).finished||r.players.get(old.tenant()).finished)throw bad("交易对方已结束");
        if(type.equals("reject")){
            r.leases.remove(old.id());tradeEvent(r,o,old,old.tenant(),next);return;
        }
        var inst=instrument(r,old.site(),g);
        Telescope scope=cfg.instrument(inst.site.telescope());
        Terms terms=merge(old.terms(),c.terms());validate(terms,r,cfg,scope);
        if(terms==null||terms.start()==null||terms.seconds()==null)throw bad("报价须指定未来开快门时刻和曝光秒数");
        if(type.equals("quote")){
            price(c.price());double expiry=c.expires()==null?terms.start():c.expires();
            future(expiry,r.now,cfg);if(expiry>terms.start())throw bad("报价有效期不可晚于开快门");
            // A new quote has a new ID. An acceptance can never silently bind a revised price.
            int priority=c.priority()==null?0:c.priority();
            if(priority<0||priority>100)throw bad("报价优先级须在 0 至 100 之间");
            BigDecimal cost=scope.perSecond().multiply(terms.seconds()).setScale(2,java.math.RoundingMode.CEILING);
            Lease quote=new Lease(o.id(),old.tenant(),old.owner(),old.site(),terms,old.bid(),c.price(),expiry,"quoted",scope.id(),cost,priority);
            r.leases.remove(old.id());r.leases.put(quote.id(),quote);tradeEvent(r,o,quote,old.tenant(),next);
        }else{
            if(!old.state().equals("quoted")||r.now>=old.expires())throw bad("需要有效报价");
            if(!scope.id().equals(old.telescope()))throw bad("设备已更换，请索取新报价");
            if(!Objects.equals(terms.start(),old.terms().start())||terms.seconds().compareTo(old.terms().seconds())!=0)throw bad("接受报价时不能更改机时");
            if(terms.az()==null||terms.alt()==null||terms.band()==null)throw bad("成交前须补齐方位角、高度角和波段");
            if(scope.fieldWidthDeg()==null && terms.radius()==null)throw bad("成交前须补齐视场半径");
            if(c.terms()!=null && ((old.terms().az()!=null&&!old.terms().az().equals(terms.az()))||
                    (old.terms().alt()!=null&&!old.terms().alt().equals(terms.alt()))||
                    (old.terms().radius()!=null&&!old.terms().radius().equals(terms.radius()))||
                    (old.terms().band()!=null&&old.terms().band()!=terms.band())))throw bad("接受时只能补齐未约定的观测参数");
            Action a=new Action("observation",Validation.required(c.text(),"租用观测目的和理由",5000),c.text(),null,terms.start(),null,null,
                    terms.az(),terms.alt(),terms.radius(),null,null,null,terms.band(),terms.seconds(),inst.localId,null,null);
            reserve(r,g,o,a,inst.owner,old.price(),old.id());r.leases.remove(old.id());
            tradeEvent(r,o,old,old.owner(),next);
        }
    }
    private void tradeEvent(Room r,Order o,Lease lease,String to,Set<String> next){
        store.event(r,o.command().type(),o.actor(),to,o.id(),Map.of("order",lease,"previous",Objects.toString(o.command().lease(),""),"text",Objects.toString(o.command().text(),"")));
        if(r.players.get(to).wakeRent)next.add(to);
    }
    void reserve(Room r,ObservationWorld.Game g,Order o,Action a,String owner,BigDecimal rent,String lease){
        String actor=o.actor();Config cfg=g.rule().management();
        if(a.t()==null)throw bad("预约缺少开快门时刻");
        within(a.t(),r.now,cfg);
        boolean portable=a.siteId()==null;
        String resource=owner+"/"+(portable?"portable":a.siteId());
        // A portable move is relative to the last completed survey. A fixed site can take disjoint future slots in any order.
        if(portable&&r.bookings.stream().anyMatch(b->b.resource().equals(resource)))throw bad("便携仪器已有待完成勘测");
        State state=journal.businessState(owner,g.rule());
        var plan=ObservatoryBusiness.plan(g.rule(),state,committed(r,actor).add(rent),StepKind.OBSERVATION,a,0,g.world().station().surface(),null);
        double end=shutterEnd(a.t(),plan.exposure());within(end,a.t(),cfg);
        if(r.bookings.stream().anyMatch(b->b.resource().equals(resource)&&a.t()<b.end()&&b.start()<end))throw bad("所选时段已被占用");
        journal.matchStep(actor,o.ip(),a,plan,r.now); // Validate the request before committing a reservation.
        Booking booking=new Booking(o.id(),actor,owner,resource,lease,a,plan,a.t(),end,rent,o.ip());
        r.bookings.add(booking);
        store.event(r,"reserved",actor,owner,o.id(),bookingInfo(booking,true));
    }
    static Map<String,Object> bookingInfo(Booking b,boolean privateView){
        var info=new LinkedHashMap<String,Object>(Map.of("site",b.resource(),"start",b.start(),"end",b.end()));
        if(privateView){info.put("id",b.id());info.put("instrumentCost",b.plan().charge().cost());info.put("rent",b.rent());}
        return info;
    }
    void cancel(Room r,Order o){
        var b=r.bookings.stream().filter(x->x.id().equals(o.command().booking())&&x.actor().equals(o.actor())).findFirst().orElseThrow(()->bad("没有这笔预约"));
        if(b.lease()!=null||b.start()<=r.now)throw bad("只能撤销尚未开始的自用预约");
        r.bookings.remove(b);store.event(r,"cancelled",o.actor(),o.actor(),o.id(),Map.of("booking",b.id()));
    }
}
