package moe.pentyum.evernight.agent.astro;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import static moe.pentyum.evernight.agent.astro.PvpLedger.*;
import static moe.pentyum.evernight.agent.astro.PvpMarket.*;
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
import static moe.pentyum.evernight.agent.astro.RunProtocol.Action;
import static moe.pentyum.evernight.agent.astro.Validation.bad;

@Service
final class PvpMatch {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(PvpMatch.class);
    private final PvpStore store;
    private final PvpMarket market;
    private final RunJournal journal;
    private final WorldStore worlds;
    private final Set<String> inFlight=ConcurrentHashMap.newKeySet();
    private final ExecutorService workers=Executors.newVirtualThreadPerTaskExecutor();
    private final TransactionTemplate tx;
    PvpMatch(PvpStore store,RunJournal journal,WorldStore worlds,TransactionTemplate tx){
        market=new PvpMarket(journal,store);
        this.store=store;this.journal=journal;this.worlds=worlds;this.tx=tx;
    }
    private ObservationWorld.Game game(Room r){return worlds.runWorld(worlds.room(r.id,false).owner());}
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
    Receipt submit(String actor,String ip,String retry,Command cmd){
        if(cmd==null || cmd.type()==null)throw bad("缺少 PvP 指令类型");
        String gameId=store.gameOf(actor);
        return tx.execute(s->{
            Room r=store.require(gameId,true);
            byte[] hash=Digests.hash(store.json.writeValueAsString(cmd));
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
        String text=Validation.required(cmd.text(),"消息",5000);
        boolean broadcast=cmd.type().equals("broadcast");
        if(!broadcast && (participant(r,cmd.to()).finished||actor.equals(cmd.to())))throw bad("请选择本局其他未结束参赛者");
        store.event(r,cmd.type(),actor,broadcast?null:cmd.to(),id,Map.of("text",text));
        for(var e:r.players.entrySet())if(!e.getKey().equals(actor)&&(broadcast?e.getValue().wakeBroadcast:e.getKey().equals(cmd.to())&&e.getValue().wakeMail))next.add(e.getKey());
    }
    private void operate(Room r,ObservationWorld.Game g,Order o){
        String actor=o.actor();Player p=r.players.get(actor);Action a=o.command().action();
        if(a==null)throw bad("缺少 action");
        StepKind kind=StepKind.parse(a.type());
        if(r.now>=g.rule().management().matchDurationSeconds() && (kind.facility()||kind==StepKind.OBSERVATION))
            throw bad("比赛已到截止时刻，请提交笔记、结论或最终报告");
        if(kind==StepKind.OBSERVATION){
            String telescope=a.siteId()==null?null:journal.businessState(actor,g.rule()).site(a.siteId()).telescope();
            a=journal.freezePointing(actor,a,r.now,g.rule(),telescope);
            market.reserve(r,g,o,a,actor,BigDecimal.ZERO,null);return;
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
                    charge(base,p,BigDecimal.ZERO,g.rule().management(),false),base.location(),base.hidden(),r.now,null,base.lightFactor(),base.noiseFactor());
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
    private void clearBatch(Room r,ObservationWorld.Game g){
        Config cfg=g.rule().management();Set<String> next=new TreeSet<>();
        // One stable rank per participant, independent of arrival order; preserve each participant's own command order.
        String seed=g.world().salt()+"/"+r.now+"/"+r.phase+"/";
        Map<String,ArrayDeque<Order>> queues=new TreeMap<>();
        Map<String,String> ranks=new HashMap<>();
        for(Order o:r.orders){
            queues.computeIfAbsent(o.actor(),ignored->new ArrayDeque<>()).add(o);
            ranks.computeIfAbsent(o.actor(),actor->HexFormat.of().formatHex(Digests.hash(seed+actor)));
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
                    case "cancel" -> market.cancel(r,o);
                    case "yield" -> store.event(r,"yield",o.actor(),o.actor(),o.id(),Map.of());
                    default -> market.trade(r,g,o,next);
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
    private void advance(Room r,ObservationWorld.Game g){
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
                        base.time(),base.exposure(),base.lightFactor(),base.noiseFactor());
                return new Work(b.id(),b.actor(),journal.matchStep(b.actor(),b.ip(),b.action(),plan,r.now));
            }
            arrived(r,cfg);store.save(r);return null;
        });
        if(task==null)return;
        RunJournal.PreparedStep result=null;String error=null;
        try{result=journal.computeExposure(task.actor(),task.compute());}
        catch(ResponseStatusException failure){
            if(Thread.currentThread().isInterrupted() || failure instanceof RunSubmissionLocks.Busy)return;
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
                store.event(r,ready.reply().observation().image()==null?"catalog":"image",b.actor(),b.actor(),b.id(),Map.of("step",ready.event().step(),"round",ready.reply().observation().round()));
            }else store.event(r,"failed",b.actor(),b.owner(),b.id(),Map.of("reason",failure));
            wake(r,p);store.save(r);
        });
    }
    private List<Map<String,Object>> sites(Room r,ObservationWorld.StationRule rule,List<PvpStore.Seat> seats){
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
    Map<String,Object> read(String actor,int after){return read(actor,after,null);}
    java.util.concurrent.CompletableFuture<Map<String,Object>> waitForTurn(
            String actor,int after,Long since,int waitSeconds,String knownTurn){
        return java.util.concurrent.CompletableFuture.supplyAsync(()->{
            var room=store.gameOf(actor);
            if(room==null)throw bad("当前运行不是 PvP 对局");
            long until=System.nanoTime()+waitSeconds*1_000_000_000L;
            while(true){
                try(var change=store.subscribe(room)){
                    var view=read(actor,after,since);
                    long remaining=until-System.nanoTime();
                    if(remaining<=0 || !((List<?>)view.get("events")).isEmpty() || "finished".equals(view.get("stage"))
                            || view.get("turn")!=null && !Objects.equals(knownTurn,view.get("turn")))return view;
                    // Other processes do not share signals. Periodically recheck without holding a connection.
                    change.await(Math.min(remaining,5_000_000_000L));
                }catch(InterruptedException e){
                    Thread.currentThread().interrupt();
                    throw new java.util.concurrent.CancellationException();
                }
            }
        },workers);
    }
    Map<String,Object> read(String actor,int after,Long since){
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
            store.eventPage(r.id,actor,after,since,100).appendTo(view,after);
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
    Map<String,Object> watch(String game,Accounts.User user,int after){return watch(game,user,after,null);}
    Map<String,Object> watch(String game,Accounts.User user,int after,Long since){
        return tx.execute(s->{
            var r=store.get(game,false);if(r==null||r.stage.equals("closed"))return Map.of();
            var result=new LinkedHashMap<String,Object>();result.put("stage",r.stage);result.put("phase",r.phase);result.put("time",r.now);
            var room=worlds.room(game,false);
            result.put("canStart",r.stage.equals("lobby")&&room.canManage(user)&&r.players.size()>=2);
            var seats=store.seats(game);
            var own=seats.stream().filter(seat->seat.userId()==user.id()).map(PvpStore.Seat::run).collect(java.util.stream.Collectors.toSet());
            result.put("orders",r.leases.values().stream().filter(l->own.contains(l.tenant())||own.contains(l.owner())).toList());
            result.put("sites",sites(r,worlds.runWorld(room.owner()).rule(),seats));
            var page=own.isEmpty()?new PvpStore.Page(List.of(),0):store.accountPage(game,user.id(),after,since,100);
            page.appendTo(result,after);
            result.put("players",seats.stream().map(seat->Map.of("id",seat.run(),"playerNumber",seat.playerNumber(),
                    "name",r.players.get(seat.run()).name,"active",r.players.get(seat.run()).active,"finished",r.players.get(seat.run()).finished)).toList());return result;
        });
    }
}
