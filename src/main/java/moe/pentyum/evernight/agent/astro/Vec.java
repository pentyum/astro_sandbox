package moe.pentyum.evernight.agent.astro;

import static java.lang.Math.*;

public record Vec(double x, double y, double z) {
    static final Vec ZERO=new Vec(0,0,0), X=new Vec(1,0,0), Y=new Vec(0,1,0), Z=new Vec(0,0,1);
    static final double PC_KM=3.0856775814913673e13, AU_KM=149597870.7, C=299792.458,
        YEAR=365.25*86400, RAD=PI/180, MAS=RAD/3600000, RS=695700, RE=6371.0;
    Vec add(Vec b){return new Vec(x+b.x,y+b.y,z+b.z);}
    Vec sub(Vec b){return new Vec(x-b.x,y-b.y,z-b.z);}
    Vec mul(double k){return new Vec(x*k,y*k,z*k);}
    double dot(Vec b){return x*b.x+y*b.y+z*b.z;}
    Vec cross(Vec b){return new Vec(y*b.z-z*b.y,z*b.x-x*b.z,x*b.y-y*b.x);}
    double len(){return sqrt(dot(this));}
    Vec unit(){double n=len();return n==0?ZERO:mul(1/n);}
    Vec rotate(Vec axis,double a){return mul(cos(a)).add(axis.cross(this).mul(sin(a))).add(axis.mul(axis.dot(this)*(1-cos(a))));}
    Vec rz(double a){return new Vec(cos(a)*x-sin(a)*y,sin(a)*x+cos(a)*y,z);}
    Vec rx(double a){return new Vec(x,cos(a)*y-sin(a)*z,sin(a)*y+cos(a)*z);}
    static Vec polar(double lon,double lat){return new Vec(cos(lat)*cos(lon),cos(lat)*sin(lon),sin(lat));}
    static double bound(double x,double lo,double hi){return min(hi,max(lo,x));}
    double lon(){return hypot(x,y)<1e-14*len()?0:(toDegrees(atan2(y,x))+360)%360;}
    double lat(){return toDegrees(atan2(z,hypot(x,y)));}
    static Vec gal(Vec q){return new Vec(
        -.0548755604162154*q.x-.8734370902348850*q.y-.4838350155487132*q.z,
         .4941094278755837*q.x-.4448296299600112*q.y+.7469822444972189*q.z,
        -.8676661490190047*q.x-.1980763734312015*q.y+.4559837761750669*q.z);}
    static Vec aberrate(Vec u,Vec velocity){
        Vec b=velocity.mul(1/C);double b2=b.dot(b),bu=b.dot(u);
        double g=1/sqrt(1-b2);
        return u.mul(1/g).add(b.mul(1+g*bu/(g+1))).mul(1/(1+bu)).unit();
    }
    static double angle(Vec a,Vec b){return atan2(a.cross(b).len(),a.dot(b));}
}
