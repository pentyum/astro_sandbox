package moe.pentyum.evernight.agent.astro;

import java.util.List;
import java.util.Locale;

final class Landings {
    private Landings(){}
    record LandingId(long generation,String hostKey,String bodyKey){}
    record Landing(LandingId id,String name,String systemName,String parentName,String kind,boolean real,boolean solar){
        String label(){return systemName+" · "+(parentName.isEmpty()?"":parentName+" · ")+name;}
        boolean matches(String text){
            return (label()+" "+id.hostKey()+" "+id.bodyKey()).toLowerCase(Locale.ROOT).contains(text);
        }
    }
    record LandingPage(int total,int matches,int minimumCharacters,List<Landing> items){}
    record LandingScope(String area,String target,boolean realOnly,
                        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Boolean catalogueStarsOnly,
                        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Boolean earthExcluded){
        LandingScope(String area,String target,boolean realOnly){this(area,target,realOnly,true,true);}
        LandingScope {
            area=Validation.valid(area,"any","any","solar","extra");
            target=Validation.valid(target,"any","any","moon","planet");
        }
        static LandingScope from(GameOptions options){
            return options==null?new LandingScope(null,null,false):
                    new LandingScope(options.area(),options.target(),Boolean.TRUE.equals(options.realOnly()));
        }
        @com.fasterxml.jackson.annotation.JsonProperty(access=com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public List<String> allowedGeneratedLandingTypes(){
            if(realOnly)return List.of();
            return target.equals("any")?List.of("planet","moon"):List.of(target);
        }
        boolean includes(boolean solar,String kind,boolean real){
            return (!realOnly||real) && (target.equals("any")||target.equals(kind))
                    && (area.equals("any")||solar==area.equals("solar"));
        }
        boolean includes(Landing landing){return includes(landing.solar,landing.kind,landing.real);}
    }
}
