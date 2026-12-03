package moe.pentyum.evernight.agent.astro;

import java.io.*;
import java.util.*;
import static java.lang.Math.*;

final class Bands {
    static final int COUNT=4;
    static final double SUN_V=4.82; // Johnson V (Vega), Willmer 2018.
    private static final double[][] GRID=readGrid(), COEFF=readCoefficients();
    private static List<String> lines(String file){
        try(var r=new BufferedReader(new InputStreamReader(Objects.requireNonNull(Bands.class.getResourceAsStream("/"+file))))){
            return r.lines().skip(1).toList();
        }catch(IOException e){throw new UncheckedIOException(e);}
    }
    private static double[][] gridFile(String file){
        return lines(file).stream().map(l->Arrays.stream(l.split(",")).mapToDouble(Double::parseDouble).toArray()).toArray(double[][]::new);
    }
    private static double[][] readGrid(){
        var gaia=gridFile("passband-model.csv");var v=gridFile("johnson-v-model.csv");
        if(gaia.length!=v.length)throw new IllegalStateException("V calibration grid size");
        double[][] grid=new double[gaia.length][];
        for(int i=0;i<grid.length;i++){
            double[] a=gaia[i],b=v[i];
            if(a[0]!=b[0])throw new IllegalStateException("V calibration temperature mismatch");
            grid[i]=new double[]{a[0],a[1],a[2],a[3],b[1],a[4],a[5],a[6],b[2],b[3],b[4],b[5],b[6],b[7]};
        }
        return grid;
    }
    private static double[][] readCoefficients(){
        double[][] c=new double[3][10];
        for(String line:lines("extinction-coefficients.csv")){
            String[] f=line.replace("\"","").split(",");int i=switch(f[11]){case "kG"->0;case "kBP"->1;case "kRP"->2;default->-1;};
            if(i>=0)for(int j=0;j<10;j++)c[i][j]=Double.parseDouble(f[j]);
        }return c;
    }
    static double[] spectrum(double temperature){
        double t=Vec.bound(temperature,GRID[0][0],GRID[GRID.length-1][0]);
        int lo=0,hi=GRID.length-1;
        while(hi-lo>1){int m=(hi+lo)/2;if(GRID[m][0]<=t)lo=m;else hi=m;}
        double z=(t-GRID[lo][0])/(GRID[hi][0]-GRID[lo][0]);
        double[] s=new double[GRID[0].length-1];for(int j=0;j<s.length;j++)s[j]=GRID[lo][j+1]*(1-z)+GRID[hi][j+1]*z;
        return s;
    }
    // EDR3 intrinsic BP-RP main-sequence polynomial, Fitzpatrick (2019) mean law.
    static double extinction(int band,double colour,double a0){
        double x=Vec.bound(colour,-.06,2.5), a=Vec.bound(a0,0,10);double[] k=COEFF[band];
        double ratio=k[0]+x*(k[1]+x*(k[2]+x*k[3]))+a*(k[4]+a*(k[5]+a*k[6]))+x*a*(k[7]+x*k[8]+a*k[9]);
        return max(0,a0)*max(0,ratio);
    }
    private static final double[] DUST_NODES={0,1,2,4,8,16};
    static double vExtinction(double[] spectrum,double a0){
        if(a0<=0)return 0;
        int i=1;
        while(i<DUST_NODES.length-1 && DUST_NODES[i]<a0)i++;
        double low=i==1?0:spectrum[2*COUNT+i-2],high=spectrum[2*COUNT+i-1];
        return low+(high-low)*(a0-DUST_NODES[i-1])/(DUST_NODES[i]-DUST_NODES[i-1]);
    }
    static double estimatedT(double bpRp){
        double x=Vec.bound(bpRp,-.35,4.2);return Vec.bound(8500/(1+.58*x+.07*x*x),2300,24000);
    }
    static double mag(double flux){return -2.5*log10(flux);}
    static double flux(double mag){return pow(10,-.4*mag);}
}
