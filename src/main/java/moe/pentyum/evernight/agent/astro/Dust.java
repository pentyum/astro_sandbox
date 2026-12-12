package moe.pentyum.evernight.agent.astro;

import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import org.springframework.stereotype.Component;
import org.springframework.core.env.Environment;
import static java.lang.Math.*;

// Two heliocentric Galactic Cartesian grids in A0 magnitudes per parsec.
@Component
final class Dust {
    private record Grid(int n,double step,FloatBuffer data){
        double at(Vec p){
            double x=p.x()/step+(n-1)*.5,y=p.y()/step+(n-1)*.5,z=p.z()/step+(n-1)*.5;
            int i=(int)floor(x),j=(int)floor(y),k=(int)floor(z);
            if(i<0||j<0||k<0||i>=n-1||j>=n-1||k>=n-1)return 0;
            x-=i;y-=j;z-=k;double sum=0;
            for(int a=0;a<2;a++)for(int b=0;b<2;b++){
                int index=((i+a)*n+j+b)*n+k;
                sum+=(a==0?1-x:x)*(b==0?1-y:y)*((1-z)*data.get(index)+z*data.get(index+1));
            }return sum;
        }
    }
    private final Path dir;
    private record Pair(Grid inner,Grid outer){}
    private volatile Pair grids;
    Dust(Environment env) {
        dir=Path.of(env.getProperty("ASTRO_DUST_DIR","/mnt/data/yaoyao/astro-catalog-import/extinction/runtime"));
    }
    private Pair ready(){
        Pair value=grids;if(value!=null)return value;
        synchronized(this){
            try{
                if(grids==null){
                    Path pointer=dir.resolve("current");
                    Path generation=Files.isSymbolicLink(pointer)?pointer.toRealPath():dir;
                    grids=new Pair(load(generation.resolve("inner.f32"),145,1),load(generation.resolve("outer.f32"),251,10));
                }
            }
            catch(IOException e){throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,"三维尘埃图尚未就绪",e);}
            return grids;
        }
    }
    private static Grid load(Path path,int n,double step)throws IOException{
        try(FileChannel c=FileChannel.open(path,StandardOpenOption.READ)){
            long size=(long)n*n*n*4;
            if(c.size()!=size)throw new IOException("Incomplete dust grid: "+path);
            return new Grid(n,step,c.map(FileChannel.MapMode.READ_ONLY,0,size).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer());
        }
    }
    double column(Vec from,Vec to){
        Pair grid=ready();
        Vec d=to.sub(from);double length=d.len();
        if(length==0)return 0;
        Vec u=d.mul(1/length);double b=from.dot(u),disc=b*b+1250*1250-from.dot(from);
        if(disc<=0)return 0;
        double end=min(length,-b+sqrt(disc)),s=max(0,-b-sqrt(disc)),sum=0;
        while(s<end){
            Vec p=from.add(u.mul(s));double rad=p.len(),h=min(end-s,rad<70?1:5);
            Vec mid=p.add(u.mul(.5*h));double r=mid.len();
            double v=r<67?grid.inner.at(mid):r>71?grid.outer.at(mid):
                ((71-r)*grid.inner.at(mid)+(r-67)*grid.outer.at(mid))*.25;
            sum+=h*v;s+=h;
        }return sum;
    }
}
