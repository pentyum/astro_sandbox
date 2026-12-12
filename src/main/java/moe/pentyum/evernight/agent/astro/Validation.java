package moe.pentyum.evernight.agent.astro;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Shared validation and the existing request error contract. */
final class Validation {
    private Validation(){}
    static void range(double x,double lo,double hi,String name){
        if(!Double.isFinite(x)||x<lo||x>hi)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,name+" 超出有效范围");
    }
    static void finite(double x,String name){if(!Double.isFinite(x))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,name+" 需要有限数值");}
    static void angles(double lon,double lat,double radius,Double mag,double maxMag){
        finite(lon,"经度");range(lat,-90,90,"纬度");range(radius,0.001,180,"天区半径");
        if(mag!=null)range(mag,-30,maxMag,"极限星等");
    }
    static String valid(String v,String fallback,String... choices){
        String value=v==null?fallback:v;if(!List.of(choices).contains(value))throw bad("无效筛选项");return value;
    }
    static ResponseStatusException bad(String msg){return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,msg);}
    static int count(Integer v,int def,int lo,int hi){int n=v==null?def:v;if(n<lo||n>hi)throw bad("天体数量超出范围");return n;}
    static String required(String v,String field,int limit){
        if(v==null||v.isBlank()||v.length()>limit)throw Validation.bad(field+" 不能为空且最多 "+limit+" 字符");
        return v.strip();
    }
}
