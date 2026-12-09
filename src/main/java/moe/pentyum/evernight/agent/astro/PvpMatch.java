package moe.pentyum.evernight.agent.astro;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import jakarta.annotation.PreDestroy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import static moe.pentyum.evernight.agent.astro.ObservatoryBusiness.*;
import static moe.pentyum.evernight.agent.astro.PvpStore.*;
import moe.pentyum.evernight.agent.astro.PvpStore.Order;
import static moe.pentyum.evernight.agent.astro.RunJournal.Action;
import static moe.pentyum.evernight.agent.astro.WorldFactory.bad;

@Service
final class PvpMatch {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(PvpMatch.class);
    private final PvpStore store;
    private final RunJournal journal;
    private final WorldStore worlds;
    private final Set<String> inFlight=ConcurrentHashMap.newKeySet();
    private final ExecutorService workers=Executors.newVirtualThreadPerTaskExecutor();
    private final TransactionTemplate tx;
    PvpMatch(PvpStore store,RunJournal journal,WorldStore worlds,TransactionTemplate tx){
        this.store=store;this.journal=journal;this.worlds=worlds;this.tx=tx;
    }
    private WorldStore.Game game(Room r){return worlds.runWorld(worlds.room(r.id,false).owner());}
    void start(String id,Accounts.User user){
        tx.executeWithoutResult(s->{
            Room r=store.require(id,true);
            var room=worlds.room(id,false);
            if(!room.canManage(user))throw Accounts.forbidden();
            if(!r.stage.equals("lobby"))throw conflict("只有候场中的房间可以开赛");
            if(r.players.size()<2)throw bad("至少两位 Agent 登记后才能开始比赛");
            r.stage="running";r.phase=1;
            for(var p:r.players.values())wake(r,p);
            deadline(r,worlds.runWorld(room.owner()).rule().management());store.event(r,"started",null,null,null,Map.of());store.save(r);
        });
    }
    private static void wake(Room r,Player p){
        if(!p.finished){p.active=true;p.seenAt=r.now;p.turn=UUID.randomUUID().toString();}
    }
    private static void deadline(Room r,Config cfg){r.deadline=System.currentTimeMillis()+1000L*cfg.phaseTimeoutSeconds();}
    private static BigDecimal held(Room r,String actor){
        return r.bookings.stream().filter(b->b.actor().equals(actor)).map(b->b.plan().charge().cost().add(b.rent())).reduce(BigDecimal.ZERO,BigDecimal::add);
    }
    private static BigDecimal committed(Room r,String actor){
        var p=r.players.get(actor);return p.spent.subtract(p.income).add(held(r,actor));
    }
    private static void within(double t,double from,Config cfg){
        if(!Double.isFinite(t)||t<from||t>cfg.matchDurationSeconds())throw bad("时刻须在当前公共时刻与比赛截止时刻之间");
    }
    private static void future(double t,double now,Config cfg){within(t,now,cfg);if(t<=now)throw bad("预约或唤醒时刻须晚于当前时刻");}
    private static Player participant(Room r,String id){
        var p=id==null?null:r.players.get(id);if(p==null)throw bad("本局没有该参赛者");return p;
    }
    Receipt submit(String actor,String ip,String retry,Command cmd){
        if(cmd==null || cmd.type()==null)throw bad("缺少 PvP 指令类型");
        String gameId=store.gameOf(actor);
        return tx.execute(s->{
            Room r=store.require(gameId,true);
            byte[] hash=RunJournal.hash(store.json.writeValueAsString(cmd));
            var previous=store.previous(actor,retry,hash);if(previous!=null)return previous;
            var player=participant(r,actor);String id=UUID.randomUUID().toString();
            if(r.stage.equals("lobby") && Set.of("broadcast","private").contains(cmd.type())){
                message(r,actor,cmd,id,new HashSet<>());
            }else{
                if(!r.stage.equals("running")||!player.active||!Objects.equals(player.turn,cmd.turn()))throw conflict("当前没有该行动权，请预读消息或刷新 PvP 状态");
                if(System.currentTimeMillis()>=r.deadline)throw conflict("本阶段已超时，请刷新 PvP 状态");
                if(cmd.type().equals("yield")){
                    if(cmd.wakeAt()!=null)future(cmd.wakeAt(),r.now,game(r).rule().management());
                    if(cmd.wakeAt()!=null)player.wakeAt=cmd.wakeAt();
                    if(cmd.wakeMail()!=null)player.wakeMail=cmd.wakeMail();
                    if(cmd.wakeBroadcast()!=null)player.wakeBroadcast=cmd.wakeBroadcast();
                    if(cmd.wakeRent()!=null)player.wakeRent=cmd.wakeRent();
                    player.active=false;r.orders.add(new Order(id,actor,ip,cmd));
                }else{
                    if(!Set.of("action","broadcast","private","request","quote","reject","accept","cancel").contains(cmd.type()))throw bad("未知 PvP 指令");
                    if(r.orders.stream().filter(o->o.actor().equals(actor)).count()>=32)throw bad("每阶段最多提交 32 项指令");
                    r.orders.add(new Order(id,actor,ip,cmd));
                }
            }
            Receipt result=new Receipt(id,cmd.type(),r.stage.equals("lobby")?"sent":cmd.type().equals("yield")?"waiting":"queued");
            store.remember(actor,retry,hash,result,ip);store.save(r);return result;
        });
    }
    private void message(Room r,String actor,Command cmd,String id,Set<String> next){
        String text=RunJournal.required(cmd.text(),"消息",5000);
        boolean broadcast=cmd.type().equals("broadcast");
        if(!broadcast && (participant(r,cmd.to()).finished||actor.equals(cmd.to())))throw bad("请选择本局其他未结束参赛者");
        store.event(r,cmd.type(),actor,broadcast?null:cmd.to(),id,Map.of("text",text));
        for(var e:r.players.entrySet())if(!e.getKey().equals(actor)&&(broadcast?e.getValue().wakeBroadcast:e.getKey().equals(cmd.to())&&e.getValue().wakeMail))next.add(e.getKey());
    }
    private record Instrument(String owner,int localId,Site site){}
    private Instrument instrument(Room r,String key,WorldStore.Game g){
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
        if(t.az()!=null)GalaxyApi.finite(t.az(),"方位角");
        if(t.alt()!=null)GalaxyApi.range(t.alt(),-90,90,"高度角");
        if(t.radius()!=null)GalaxyApi.range(t.radius(),.001,scope.fieldRadiusDeg(),"天区半径");
    }
    private void trade(Room r,WorldStore.Game g,Order o,Set<String> next){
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
            if(terms.az()==null||terms.alt()==null||terms.radius()==null||terms.band()==null)throw bad("成交前须补齐方位角、高度角、视场半径和波段");
            if(c.terms()!=null && ((old.terms().az()!=null&&!old.terms().az().equals(terms.az()))||
                    (old.terms().alt()!=null&&!old.terms().alt().equals(terms.alt()))||
                    (old.terms().radius()!=null&&!old.terms().radius().equals(terms.radius()))||
                    (old.terms().band()!=null&&old.terms().band()!=terms.band())))throw bad("接受时只能补齐未约定的观测参数");
            Action a=new Action("observation",RunJournal.required(c.text(),"租用观测目的和理由",5000),c.text(),null,terms.start(),null,null,
                    terms.az(),terms.alt(),terms.radius(),null,null,null,terms.band(),terms.seconds(),inst.localId,null,null);
            reserve(r,g,o,a,inst.owner,old.price(),old.id());r.leases.remove(old.id());
            tradeEvent(r,o,old,old.owner(),next);
        }
    }
    private void tradeEvent(Room r,Order o,Lease lease,String to,Set<String> next){
        store.event(r,o.command().type(),o.actor(),to,o.id(),Map.of("order",lease,"previous",Objects.toString(o.command().lease(),""),"text",Objects.toString(o.command().text(),"")));
        if(r.players.get(to).wakeRent)next.add(to);
    }
    private void reserve(Room r,WorldStore.Game g,Order o,Action a,String owner,BigDecimal rent,String lease){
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
    private static Map<String,Object> bookingInfo(Booking b,boolean privateView){
        var info=new LinkedHashMap<String,Object>(Map.of("site",b.resource(),"start",b.start(),"end",b.end()));
        if(privateView){info.put("id",b.id());info.put("instrumentCost",b.plan().charge().cost());info.put("rent",b.rent());}
        return info;
    }
    private void operate(Room r,WorldStore.Game g,Order o){
        String actor=o.actor();Player p=r.players.get(actor);Action a=o.command().action();
        if(a==null)throw bad("缺少 action");
        StepKind kind=StepKind.parse(a.type());
        if(r.now>=g.rule().management().matchDurationSeconds() && (kind.facility()||kind==StepKind.OBSERVATION))
            throw bad("比赛已到截止时刻，请提交笔记、结论或最终报告");
        if(kind==StepKind.OBSERVATION){
            a=journal.freezePointing(actor,a,r.now,g.rule(),a.siteId()==null?180:g.rule().management().instrument(journal.businessState(actor,g.rule()).site(a.siteId()).telescope()).fieldRadiusDeg());
            reserve(r,g,o,a,actor,BigDecimal.ZERO,null);return;
        }
        Plan plan=null;
        if(kind.facility()){
            if(a.t()!=null && a.t()!=r.now)throw bad("建站和换机在当前时刻执行");
            if(kind==StepKind.EQUIP && r.bookings.stream().anyMatch(b->b.resource().equals(actor+"/"+o.command().action().siteId())))throw bad("该台址仍有预约，不能换机");
            var state=journal.businessState(actor,g.rule());
            if(kind==StepKind.BUILD_SITE && a.surveyStep()==null && r.bookings.stream().anyMatch(b->b.resource().equals(actor+"/portable")))throw bad("请指定已完成的勘测步骤或等待本次勘测");
            var base=ObservatoryBusiness.plan(g.rule(),state,committed(r,actor),kind,a,0,g.world().station().surface(),
                    a.surveyStep()==null?null:journal.surveyPoint(actor,a.surveyStep()));
            if(base.time()>r.now)throw bad("台址尚未就绪");
            var next=base.next();
            plan=new Plan(new State(r.now,next.surveyLocation(),next.surveyHidden(),next.surveyAvailableAt(),next.surveyStep(),next.sites()),
                    charge(base,p,BigDecimal.ZERO,g.rule().management(),false),base.location(),base.hidden(),r.now,null,base.maxRadius(),base.lightFactor(),base.noiseFactor());
        }
        if(kind==StepKind.FINAL && r.bookings.stream().anyMatch(b->b.actor().equals(actor)||b.owner().equals(actor)))throw bad("须先完成已成交机时或撤销自己的未开始预约");
        var prepared=journal.matchStep(actor,o.ip(),a,plan,r.now).get();
        journal.commitMatchStep(actor,prepared,plan==null?null:plan.next());
        if(plan!=null){p.spent=p.spent.add(plan.charge().cost());
            store.event(r,kind.wireName(),actor,null,o.id(),Map.of("site",actor+"/"+plan.charge().siteId(),"telescope",plan.charge().telescope()));
        }else if(kind==StepKind.FINAL){
            p.finished=true;p.active=false;
            r.leases.values().removeIf(l->{
                if(!l.owner().equals(actor)&&!l.tenant().equals(actor))return false;
                store.event(r,"expired",l.owner(),l.tenant(),l.id(),Map.of("reason","一方已提交最终报告"));return true;
            });
            store.event(r,"finished",actor,null,o.id(),Map.of());
        }else store.event(r,kind.wireName(),actor,actor,o.id(),Map.of("step",prepared.event().step()));
    }
    private static Charge charge(Plan base,Player p,BigDecimal rent,Config cfg,boolean rented){
        var c=base.charge();BigDecimal total=c.cost().add(rent),spent=p.spent.add(total);
        return new Charge(rented?"rented_exposure":c.activity(),c.siteId(),c.telescope(),total,cfg.remaining(spent.subtract(p.income)),spent,c.surveyStep());
    }
    private void cancel(Room r,Order o){
        var b=r.bookings.stream().filter(x->x.id().equals(o.command().booking())&&x.actor().equals(o.actor())).findFirst().orElseThrow(()->bad("没有这笔预约"));
        if(b.lease()!=null||b.start()<=r.now)throw bad("只能撤销尚未开始的自用预约");
        r.bookings.remove(b);store.event(r,"cancelled",o.actor(),o.actor(),o.id(),Map.of("booking",b.id()));
    }
    private void clearBatch(Room r,WorldStore.Game g){
        Config cfg=g.rule().management();Set<String> next=new TreeSet<>();
        // One stable rank per participant, independent of arrival order; preserve each participant's own command order.
        String seed=g.world().salt()+"/"+r.now+"/"+r.phase+"/";
        Map<String,ArrayDeque<Order>> queues=new TreeMap<>();
        Map<String,String> ranks=new HashMap<>();
        for(Order o:r.orders){
            queues.computeIfAbsent(o.actor(),ignored->new ArrayDeque<>()).add(o);
            ranks.computeIfAbsent(o.actor(),actor->HexFormat.of().formatHex(RunJournal.hash(seed+actor)));
        }
        var byPriority=Comparator.<Order>comparingInt(o->{
            Lease l="accept".equals(o.command().type())?r.leases.get(o.command().lease()):null;
            return l==null?0:-l.priority();
        }).thenComparing(o->ranks.get(o.actor()));
        while(!queues.isEmpty()){
            Order o=queues.values().stream().map(ArrayDeque::getFirst).min(byPriority).orElseThrow();
            var queue=queues.get(o.actor());queue.removeFirst();if(queue.isEmpty())queues.remove(o.actor());
            try{
                if(r.players.get(o.actor()).finished && !o.command().type().equals("yield"))throw bad("参赛者已结束");
                switch(o.command().type()){
                    case "action" -> operate(r,g,o);
                    case "broadcast","private" -> message(r,o.actor(),o.command(),o.id(),next);
                    case "cancel" -> cancel(r,o);
                    case "yield" -> store.event(r,"yield",o.actor(),o.actor(),o.id(),Map.of());
                    default -> trade(r,g,o,next);
                }
            }catch(ResponseStatusException invalid){
                store.event(r,"rejected",o.actor(),o.actor(),o.id(),Map.of("command",o.command().type(),"reason",Objects.toString(invalid.getReason(),"无效操作")));
                next.add(o.actor());
            }
        }
        r.orders.clear();next.removeIf(run->r.players.get(run).finished);
        if(!next.isEmpty() && r.phase<3){
            r.phase++;for(String run:next)wake(r,r.players.get(run));deadline(r,cfg);return;
        }
        for(String run:next){var p=r.players.get(run);double t=BigDecimal.valueOf(r.now).add(new BigDecimal("0.001")).doubleValue();p.wakeAt=p.wakeAt==null?t:Math.min(t,p.wakeAt);}
        advance(r,g);
    }
    private void advance(Room r,WorldStore.Game g){
        Config cfg=g.rule().management();
        if(r.now>=cfg.matchDurationSeconds()||r.players.values().stream().allMatch(p->p.finished)){finish(r);return;}
        double next=cfg.matchDurationSeconds();
        for(var b:r.bookings)next=Math.min(next,b.end());
        for(var l:r.leases.values())if(l.expires()!=null)next=Math.min(next,l.expires());
        for(var p:r.players.values())if(!p.finished&&p.wakeAt!=null)next=Math.min(next,p.wakeAt);
        r.now=next;r.phase=1;r.stage="settling";
    }
    private void finish(Room r){store.close(r);journal.finishRoom(r.id,worlds.room(r.id,false).owner(),"pvp","对抗赛结束。");}
    private void arrived(Room r,Config cfg){
        r.leases.values().removeIf(l->{
            if(l.expires()==null||l.expires()>r.now)return false;
            store.event(r,"expired",l.owner(),l.tenant(),l.id(),Map.of());
            for(var actor:List.of(l.owner(),l.tenant())){
                Player p=r.players.get(actor);if(p.wakeRent)wake(r,p);
            }
            return true;
        });
        if(r.now>=cfg.matchDurationSeconds()){
            store.event(r,"last_turn",null,null,null,Map.of());
            for(var p:r.players.values()){p.wakeAt=null;wake(r,p);}
        }
        for(var p:r.players.values())if(!p.finished&&p.wakeAt!=null&&p.wakeAt<=r.now){p.wakeAt=null;wake(r,p);}
        r.stage="running";deadline(r,cfg);
    }

    @Scheduled(fixedDelay=500)
    void tick(){
        for(var id:store.running())if(inFlight.add(id)){
            workers.submit(()->{
                try{tick(id);}
                catch(RuntimeException e){LOG.error("PvP 调度失败 {}",id,e);}
                finally{inFlight.remove(id);}
            });
        }
    }
    @PreDestroy void stop(){workers.shutdownNow();}
    private record Work(String booking,String actor,Supplier<RunJournal.PreparedStep> compute){}
    void tick(String id){
        Work task=tx.execute(s->{
            Room r=store.require(id,true);
            if(r.stage.equals("running")){
                if(r.players.values().stream().anyMatch(p->p.active) && System.currentTimeMillis()<r.deadline)return null;
                for(var p:r.players.values())p.active=false;
                clearBatch(r,game(r));store.save(r);return null;
            }
            if(!r.stage.equals("settling"))return null;
            var g=game(r);var cfg=g.rule().management();
            for(Booking b:r.bookings)if(b.end()<=r.now){
                Plan base=b.plan();var plan=new Plan(base.next(),charge(base,r.players.get(b.actor()),b.rent(),cfg,b.lease()!=null),base.location(),base.hidden(),
                        base.time(),base.exposure(),base.maxRadius(),base.lightFactor(),base.noiseFactor());
                return new Work(b.id(),b.actor(),journal.matchStep(b.actor(),b.ip(),b.action(),plan,r.now));
            }
            arrived(r,cfg);store.save(r);return null;
        });
        if(task==null)return;
        RunJournal.PreparedStep result=null;String error=null;
        try{result=journal.computeExposure(task.actor(),task.compute());}
        catch(ResponseStatusException failure){
            if(Thread.currentThread().isInterrupted())return;
            error=Objects.toString(failure.getReason(),"曝光计算失败");
        }
        catch(RuntimeException failure){LOG.error("PvP 曝光计算失败 {}",task.booking(),failure);error="曝光计算失败，已释放经费和机时";}
        var ready=result;var failure=error;
        tx.executeWithoutResult(s->{
            Room r=store.require(id,true);
            var b=r.bookings.stream().filter(x->x.id().equals(task.booking())).findFirst().orElse(null);
            if(!r.stage.equals("settling")||b==null)return; // A second worker or room closure won the commit.
            var p=r.players.get(b.actor());r.bookings.remove(b);
            if(failure==null){
                State state=journal.businessState(b.actor(),game(r).rule());
                if(b.action().siteId()==null){
                    state=new State(r.now,b.plan().location(),true,r.now,ready.event().step(),state.sites());
                    journal.saveBusinessState(b.actor(),state);
                }else{
                    var owner=b.owner().equals(b.actor())?state:journal.businessState(b.owner(),game(r).rule());
                    var site=owner.site(b.action().siteId());
                    var sites=new ArrayList<>(owner.sites());
                    sites.set(site.id()-1,new Site(site.id(),site.location(),site.hidden(),site.telescope(),r.now));
                    journal.saveBusinessState(b.owner(),new State(r.now,owner.surveyLocation(),owner.surveyHidden(),
                            owner.surveyAvailableAt(),owner.surveyStep(),sites));
                }
                journal.commitMatchStep(b.actor(),ready,null);
                p.spent=p.spent.add(ready.event().charge().cost());p.rentPaid=p.rentPaid.add(b.rent());
                if(b.lease()!=null){
                    var owner=r.players.get(b.owner());owner.income=owner.income.add(b.rent());owner.leasedSeconds=owner.leasedSeconds.add(b.plan().exposure());
                    store.event(r,"paid",b.actor(),b.owner(),b.id(),Map.of("rent",b.rent(),"instrumentCost",b.plan().charge().cost(),"seconds",b.plan().exposure()));
                }
                store.event(r,"catalog",b.actor(),b.actor(),b.id(),Map.of("step",ready.event().step(),"round",ready.reply().observation().round()));
            }else store.event(r,"failed",b.actor(),b.owner(),b.id(),Map.of("reason",failure));
            wake(r,p);store.save(r);
        });
    }
    private List<Map<String,Object>> sites(Room r,WorldStore.StationRule rule,List<PvpStore.Seat> seats){
        var result=new ArrayList<Map<String,Object>>();
        var states=store.businessStates(r.id);
        for(var seat:seats){
            String run=seat.run();var state=states.get(run);
            if(state==null)continue;
            for(var site:state.sites()){
                String key=run+"/"+site.id();
                var busy=r.bookings.stream().filter(b->b.resource().equals(key)).map(b->bookingInfo(b,false)).toList();
                result.add(Map.of("site",key,"label",seat.siteLabel(site.id()),"owner",run,"telescope",rule.management().instrument(site.telescope()),"reserved",busy));
            }
        }
        return result;
    }
    static Map<String,Object> finances(Room r,String actor,Config cfg){
        var p=r.players.get(actor);BigDecimal reserved=held(r,actor);
        var m=new LinkedHashMap<String,Object>(Map.of("totalSpent",p.spent,"rentPaid",p.rentPaid,"rentIncome",p.income,
                "instrumentAndFacilityCost",p.spent.subtract(p.rentPaid),"leasedSeconds",p.leasedSeconds,"reserved",reserved));
        m.put("available",cfg.remaining(committed(r,actor)));return m;
    }
    Map<String,Object> read(String actor,int after){
        return tx.execute(s->{
            Room r=store.require(store.gameOf(actor),false);var p=participant(r,actor);var view=new LinkedHashMap<String,Object>();
            boolean active=r.stage.equals("running")&&p.active;
            view.put("stage",p.finished?"finished":r.stage.equals("lobby")?"lobby":active?"active":"waiting");
            view.put("time",p.seenAt);view.put("turn",active?p.turn:null);view.put("phase",active?r.phase:null);
            if(active)view.put("deadline",Instant.ofEpochMilli(r.deadline).toString());
            view.put("wakeAt",p.wakeAt);view.put("wakeMail",p.wakeMail);view.put("wakeRent",p.wakeRent);view.put("wakeBroadcast",p.wakeBroadcast);
            var seats=store.seats(r.id);
            view.put("players",seats.stream().map(seat->Map.of("id",seat.run(),"playerNumber",seat.playerNumber(),
                    "name",r.players.get(seat.run()).name,"finished",r.players.get(seat.run()).finished)).toList());
            var rule=game(r).rule();
            view.put("funds",finances(r,actor,rule.management()));
            view.put("sites",sites(r,rule,seats));
            view.put("bookings",r.bookings.stream().filter(b->b.actor().equals(actor)||b.owner().equals(actor)).map(b->bookingInfo(b,true)).toList());
            view.put("orders",r.leases.values().stream().filter(l->l.owner().equals(actor)||l.tenant().equals(actor)).toList());
            var events=store.events(r.id,actor,after,100);view.put("events",events);view.put("cursor",after+events.size());
            return view;
        });
    }
    Map<String,Object> archiveHistory(String id,int after,Accounts.User user){
        var room=store.get(id,false);
        if(room!=null){
            if(!user.admin()&&!journal.matchParticipant(id,user.id()))throw Accounts.forbidden();
            List<Log> events=room.stage.equals("closed")?store.events(id,null,after,100):
                    journal.matchParticipant(id,user.id())?store.accountEvents(id,user.id(),after,100):List.of();
            return Map.of("events",events,"cursor",after+events.size(),"more",events.size()==100);
        }
        boolean all=user.admin()&&!journal.privateLiveRun(id);
        if(!all && journal.ownerOf(id)!=user.id())throw Accounts.forbidden();
        return history(id,after,all);
    }
    Map<String,Object> history(String actor,int after,boolean admin){
        String game=store.gameOf(actor);
        if(game==null)throw bad("当前存档不是 PvP 对局");
        var events=store.events(game,admin?null:actor,after,100);
        return Map.of("events",events,"cursor",after+events.size(),"more",events.size()==100);
    }
    Map<String,Object> watch(String game,Accounts.User user,int after){
        return tx.execute(s->{
            var r=store.get(game,false);if(r==null||r.stage.equals("closed"))return Map.of();
            var result=new LinkedHashMap<String,Object>();result.put("stage",r.stage);result.put("phase",r.phase);result.put("time",r.now);
            var room=worlds.room(game,false);
            result.put("canStart",r.stage.equals("lobby")&&room.canManage(user)&&r.players.size()>=2);
            var seats=store.seats(game);
            var own=seats.stream().filter(seat->seat.userId()==user.id()).map(PvpStore.Seat::run).collect(java.util.stream.Collectors.toSet());
            result.put("orders",r.leases.values().stream().filter(l->own.contains(l.tenant())||own.contains(l.owner())).toList());
            result.put("sites",sites(r,worlds.runWorld(room.owner()).rule(),seats));List<Log> events=own.isEmpty()?List.of():store.accountEvents(game,user.id(),after,100);result.put("events",events);result.put("cursor",after+events.size());
            result.put("players",seats.stream().map(seat->Map.of("id",seat.run(),"playerNumber",seat.playerNumber(),
                    "name",r.players.get(seat.run()).name,"active",r.players.get(seat.run()).active,"finished",r.players.get(seat.run()).finished)).toList());return result;
        });
    }
}
