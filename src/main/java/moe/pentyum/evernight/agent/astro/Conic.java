package moe.pentyum.evernight.agent.astro;

import java.util.*;
import static java.lang.Math.*;

/** An implicit quadratic boundary in the source tangent plane. */
record Conic(double xx,double xy,double yy,double lx,double ly,double c){
    static final Conic DISK=new Conic(-1,0,-1,0,0,1);
    static Conic gram(Vec o,Vec x,Vec y){return new Conic(x.dot(x),2*x.dot(y),y.dot(y),2*o.dot(x),2*o.dot(y),o.dot(o));}
    Conic minus(Conic b){return new Conic(xx-b.xx,xy-b.xy,yy-b.yy,lx-b.lx,ly-b.ly,c-b.c);}
    Conic unit(){
        double m=max(max(abs(xx),abs(xy)),max(max(abs(yy),abs(lx)),max(abs(ly),abs(c))));
        return m==0?this:new Conic(xx/m,xy/m,yy/m,lx/m,ly/m,c/m);
    }
    double at(double x,double y){return fma(y,fma(yy,y,fma(xy,x,ly)),fma(x,fma(xx,x,lx),c));}
    void ordinates(double x,double bottom,double top,List<Double> cuts){
        double b=fma(xy,x,ly),d=fma(fma(xx,x,lx),x,c);
        if(yy==0){if(b!=0)add(cuts,-d/b,bottom,top);return;}
        double discriminant=fma(b,b,-4*yy*d);
        if(discriminant<=0)return; // an isolated tangent changes no open interval
        double q=-.5*(b+copySign(sqrt(discriminant),b));
        add(cuts,q/yy,bottom,top);add(cuts,d/q,bottom,top);
    }
    void extrema(List<Double> cuts){
        var b=new double[]{ly,xy};var d=new double[]{c,lx,xx};
        if(yy!=0)split(sub(mul(b,b),scale(d,4*yy)),cuts);
        else {split(b,cuts);if(ly==0&&xy==0)split(d,cuts);}
    }
    void intersections(Conic other,List<Double> cuts){
        // Eliminate y between a*y²+b*y+c and d*y²+e*y+f. Real roots partition x into
        // open slabs in which the order of all boundary crossings on a vertical ray is fixed.
        var b=new double[]{ly,xy};var c0=new double[]{c,lx,xx};
        var e=new double[]{other.ly,other.xy};var f=new double[]{other.c,other.lx,other.xx};
        var bfce=sub(mul(b,f),mul(c0,e));
        if(yy==0 && other.yy==0){split(bfce,cuts);return;}
        var afcd=sub(scale(f,yy),scale(c0,other.yy));
        var aebd=sub(scale(e,yy),scale(b,other.yy));
        split(sub(mul(afcd,afcd),mul(aebd,bfce)),cuts);
    }
    private static double[] scale(double[] a,double k){
        double[] p=a.clone();for(int i=0;i<p.length;i++)p[i]*=k;return p;
    }
    private static double[] sub(double[] a,double[] b){
        double[] p=Arrays.copyOf(a,max(a.length,b.length));for(int i=0;i<b.length;i++)p[i]-=b[i];return p;
    }
    private static double[] mul(double[] a,double[] b){
        double[] p=new double[a.length+b.length-1];
        for(int i=0;i<a.length;i++)for(int j=0;j<b.length;j++)p[i+j]=fma(a[i],b[j],p[i+j]);
        return p;
    }
    private static double eval(double[] a,int n,double x){
        double v=a[n];while(n>0)v=fma(v,x,a[--n]);return v;
    }
    private static void add(List<Double> cuts,double v,double lo,double hi){if(v>lo && v<hi)cuts.add(v);}
    private static void split(double[] a,List<Double> cuts){
        int n=a.length-1;while(n>0 && a[n]==0)n--;
        if(n==0)return;
        if(n==1){add(cuts,-a[0]/a[1],-1,1);return;}
        double[] derivative=new double[n];
        for(int i=0;i<n;i++)derivative[i]=(i+1)*a[i+1];
        var turns=new ArrayList<Double>();split(derivative,turns);
        // Keeping stationary points also captures even-multiplicity contacts.
        cuts.addAll(turns);turns.add(-1.);turns.add(1.);Collections.sort(turns);
        for(int i=1;i<turns.size();i++){
            double lo=turns.get(i-1),hi=turns.get(i),left=eval(a,n,lo),right=eval(a,n,hi);
            if(left==0||right==0||(left>0)==(right>0))continue;
            for(int j=0;j<60;j++){
                double mid=(lo+hi)*.5;
                if(mid==lo||mid==hi)break;
                double value=eval(a,n,mid);
                if(value==0){lo=mid;hi=mid;break;}
                if((value>0)==(left>0))lo=mid;else hi=mid;
            }
            cuts.add((lo+hi)*.5);
        }
    }
}
