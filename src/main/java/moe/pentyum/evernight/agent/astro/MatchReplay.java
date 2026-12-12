package moe.pentyum.evernight.agent.astro;

import java.math.BigDecimal;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static moe.pentyum.evernight.agent.astro.RunProtocol.Event;
import static moe.pentyum.evernight.agent.astro.PvpStore.Log;

/** Materialize a game's public-clock sequence without loading any star catalogues. */
final class MatchReplay {
    record Member(PvpStore.Seat seat,String agentName,String harness,String model,String modelFamily,List<Event> events,SiteFilm film){}
    record Source(String run,int step){}
    record Scene(Member member,Event event,Log log){}
    record Result(List<ObjectNode> steps,SiteFilm film){}
    static Result assemble(JsonMapper json,List<Member> members,List<PvpStore.Seat> seats,List<Log> log,ObservationWorld.Game game,Stars.Star host){
        Map<String,Member> byId=new LinkedHashMap<>();
        Map<String,Deque<Event>> pending=new HashMap<>();
        for(var m:members){byId.put(m.seat.run(),m);pending.put(m.seat.run(),new ArrayDeque<>(m.events));}
        List<Scene> scenes=new ArrayList<>();
        Map<String,PvpStore.Seat> seatByRun=new HashMap<>();
        for(var seat:seats)seatByRun.put(seat.run(),seat);
        Map<String,PvpStore.Seat> bookingOwners=new HashMap<>();
        for(var entry:log){
            var m=byId.get(entry.sender());
            var data=json.valueToTree(entry.data());
            if(entry.type().equals("reserved"))bookingOwners.put(entry.orderId(),seatByRun.get(entry.recipient()));
            String kind=switch(entry.type()){
                case "catalog","image" -> "observation";
                case "finished" -> "final";
                case "note","conclusion","build_site","equip" -> entry.type();
                default -> null;
            };
            if(kind!=null && m!=null){
                var queue=pending.get(m.seat.run());Event e=queue.peek();
                if(e!=null && e.type().equals(kind) && (!data.has("step")||data.path("step").asInt()==e.step())){
                    scenes.add(new Scene(m,queue.remove(),entry));continue;
                }
            }
            if(!entry.type().equals("yield"))scenes.add(new Scene(m,null,entry));
        }
        // Early room closure records game_end in each unfinished journal, after the shared end event.
        for(var m:members)for(var e:pending.get(m.seat.run()))scenes.add(new Scene(m,e,null));
        Map<Source,Integer> indices=new HashMap<>();
        for(int i=0;i<scenes.size();i++){
            var s=scenes.get(i);
            if(s.event!=null)indices.put(new Source(s.member.seat.run(),s.event.step()),i+1);
        }
        List<SiteFilm.Station> stations=new ArrayList<>();
        Map<String,Integer> sites=new HashMap<>();
        for(var m:members)for(var local:m.film.sites()){
            int id=stations.size()+1;
            sites.put(m.seat.run()+"/"+local.id(),id);
            var history=local.history().stream().map(h->new SiteFilm.Installation(indices.get(new Source(m.seat.run(),h.step())),h.telescope(),h.availableAt())).toList();
            stations.add(new SiteFilm.Station(id,local.lat(),local.lon(),indices.get(new Source(m.seat.run(),local.builtAt())),history,m.seat.siteLabel(local.id())));
        }
        var players=new ArrayList<SiteFilm.PlayerTrack>();
        var journeys=new LinkedHashMap<Integer,ReplayJourney>();
        for(var member:members){
            member.film.journeys().forEach((step,path)->journeys.put(indices.get(new Source(member.seat.run(),step)),path));
            var positions=member.film.players().getFirst().positions().stream().map(p->p.step()==0?p:
                    new SiteFilm.Position(indices.get(new Source(member.seat.run(),p.step())),p.lat(),p.lon())).toList();
            players.add(new SiteFilm.PlayerTrack(member.seat.playerNumber(),positions));
        }
        var base=members.getFirst().film;
        List<SiteFilm.Moment> moments=new ArrayList<>();moments.add(base.moments().getFirst());
        List<ObjectNode> rows=new ArrayList<>();
        Map<Double,SiteFilm.Lighting> lights=new HashMap<>();
        Map<String,SiteFilm.Moment> last=new HashMap<>();
        Map<String,BigDecimal> income=new HashMap<>();
        for(var s:scenes){
            int n=rows.size()+1;
            var e=s.event;var m=s.member;var l=s.log;
            double clock=l!=null?l.t():Math.max(moments.getLast().t(),e.t());
            ObjectNode row;
            if(e!=null){
                row=json.valueToTree(e);
                for(var ref:row.path("references")){
                    var node=(ObjectNode)ref;
                    node.put("runStep",node.path("step").asInt());
                    node.put("step",indices.get(new Source(m.seat.run(),node.path("step").asInt())).intValue());
                }
                row.put("runStep",e.step());
            }else{
                row=json.createObjectNode().put("type",l.type()).put("text",describe(json,l,byId)).put("t",clock);
                row.putArray("references");
                row.put("isNarration",!Set.of("private","broadcast").contains(l.type()));
            }
            row.remove("sourceIp");
            row.put("step",n).put("clock",clock);
            if(l!=null){row.put("phase",l.phase());row.put("orderId",l.orderId());}
            if(m!=null)row.put("runId",m.seat.run()).put("agentName",m.agentName);
            rows.add(row);
            if(l!=null && l.type().equals("paid")){
                income.merge(l.recipient(),json.valueToTree(l.data()).path("rent").decimalValue(),BigDecimal::add);
            }
            var local=e==null?null:m.film.moments().get(e.step());
            if(local!=null)last.put(m.seat.run(),local);
            var active=local!=null?local:m==null?null:last.get(m.seat.run());
            BigDecimal spent=active==null?BigDecimal.ZERO:active.spent();
            var balance=m==null?null:game.rule().management().remaining(spent.subtract(income.getOrDefault(m.seat.run(),BigDecimal.ZERO)));
            Integer siteId=null;
            String siteLabel=null;
            if(local!=null && local.siteId()!=null){
                var owner="rented_exposure".equals(local.activity())?(l==null?null:bookingOwners.get(l.orderId())):m.seat;
                if(owner!=null){
                    siteId=sites.get(owner.run()+"/"+local.siteId());
                    siteLabel=owner.siteLabel(local.siteId());
                    row.put("siteLabel",siteLabel);
                }
            }
            double skyTime=e==null?clock:e.t();
            moments.add(new SiteFilm.Moment(n,clock,local==null?l.type():local.activity(),siteId,
                    local==null?null:local.instrument(),local==null?null:local.cost(),spent,balance,local==null?null:local.seeing(),
                    active==null?null:active.lat(),active==null?null:active.lon(),siteId==null?siteLabel:null,
                    lights.computeIfAbsent(skyTime,t->SiteFilm.illumination(game,host,t))));
        }
        return new Result(rows,new SiteFilm(base.initialLon(),stations,moments,base.shape(),false,players,journeys));
    }

    private static String describe(JsonMapper json,Log l,Map<String,Member> names){
        var d=json.valueToTree(l.data());
        var recipient=names.get(l.recipient());
        String action=switch(l.type()){
            case "started" -> "比赛开始";case "ended" -> "比赛结束";case "last_turn" -> "进入最终报告阶段";
            case "joined" -> "进入候场";case "private" -> "私信"+(recipient==null?"":recipient.agentName);
            case "broadcast" -> "向全场广播";case "request" -> "申请租用台址";case "quote" -> "报出租金";
            case "accept" -> "接受报价";case "reject" -> "拒绝租用";case "expired" -> "报价到期";
            case "paid" -> "向"+(recipient==null?"台主":recipient.agentName)+"支付租金 "+d.path("rent").asString();
            case "reserved" -> "预约曝光，时段 "+d.path("start").asString()+" 至 "+d.path("end").asString()+" 秒";
            case "failed" -> "曝光失败";case "cancelled" -> "预约撤销";case "rejected" -> "指令被拒绝";default -> l.type();
        };
        var order=d.path("order");var detail=new StringBuilder();
        if(order.isObject()){
            var owner=names.get(order.path("owner").asString());
            String site=order.path("site").asString("");
            detail.append("，").append(owner==null?"台主":owner.agentName).append("的 ").append(site.substring(site.lastIndexOf('/')+1)).append(" 号台址");
            if(order.hasNonNull("bid"))detail.append("，出价 ").append(order.path("bid").asString());
            if(order.hasNonNull("price"))detail.append("，租金 ").append(order.path("price").asString());
            if(order.hasNonNull("instrumentCost"))detail.append("，仪器费 ").append(order.path("instrumentCost").asString());
            var terms=order.path("terms");
            for(String[] field:new String[][]{{"start","开始"," 秒"},{"seconds","曝光"," 秒"},{"az","方位","°"},{"alt","高度","°"},{"radius","半径","°"},{"band","波段",""}})
                if(terms.hasNonNull(field[0]))detail.append("，").append(field[1]).append(" ").append(terms.path(field[0]).asString()).append(field[2]);
        }
        String words=d.path("text").asString(d.path("reason").asString(""));
        return action+detail+(words.isBlank()?"。":"。"+words);
    }
}
