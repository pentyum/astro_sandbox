package moe.pentyum.evernight.agent.astro;

import static java.lang.Math.*;

/** Linear, noiseless focal plane. Pixel centres run from zero to size - 1. */
final class ImagePlane {
    private final int size,halo,stride;
    private final double sigma;
    private final double[] flux,weights;
    private double[] disks,surface;

    ImagePlane(int size,double sigma){
        this.size=size;
        this.sigma=sigma;
        halo=min(128,(int)ceil(6*sigma));
        stride=size+2*halo;
        flux=new double[size*size];
        weights=new double[size];
    }

    // Abramowitz & Stegun 7.1.26 applied to the normal CDF. Integrate the PSF over
    // pixel boundaries, so subpixel phases and clipping at the edge conserve flux.
    static double cdf(double x){
        if(x==0)return .5;
        double z=abs(x)/sqrt(2),t=1/(1+.3275911*z);
        double tail=.5*t*(.254829592+t*(-.284496736+t*(1.421413741+t*(-1.453152027+t*1.061405429))))*exp(-z*z);
        return x>0?1-tail:tail;
    }
    static double noisePixels(double sigma){
        double sum=0;
        for(int i=0;i<=ceil(6*sigma);i++){
            double p=cdf((i+.5)/sigma)-cdf((i-.5)/sigma);
            sum+=(i==0?1:2)*p*p;
        }
        return 1/(sum*sum);
    }

    void add(double x,double y,double radius,double light){
        if(!(light>0)||!Double.isFinite(light))return;
        if(radius>=.75){
            disk(x,y,radius,light);
            return;
        }
        double span=6*sigma+.5;
        int left=max(0,(int)ceil(x-span)),right=min(size-1,(int)floor(x+span));
        int bottom=max(0,(int)ceil(y-span)),top=min(size-1,(int)floor(y+span));
        if(left>right||bottom>top)return;
        double low=cdf((left-.5-x)/sigma);
        for(int i=left;i<=right;i++){
            double high=cdf((i+.5-x)/sigma);
            weights[i]=(high-low)*light;
            low=high;
        }
        low=cdf((bottom-.5-y)/sigma);
        for(int j=bottom;j<=top;j++){
            double high=cdf((j+.5-y)/sigma);
            for(int i=left;i<=right;i++)flux[j*size+i]+=weights[i]*(high-low);
            low=high;
        }
    }

    // Uniform stellar disks and resolved reflective surfaces share the same final PSF.
    int size(){return size;}
    int halo(){return halo;}
    void surfacePixel(int x,int y,double light){
        if(x < -halo||y < -halo||x>=size+halo||y>=size+halo||!(light>0))return;
        if(surface==null)surface=new double[stride*stride];
        surface[(y+halo)*stride+x+halo]+=light;
    }

    private void disk(double x,double y,double r,double light){
        if(disks==null)disks=new double[stride*stride];
        // Accumulate a border before blurring. Only integrate chords that reach the sensor.
        x+=halo;y+=halo;
        int slices=max(16,(int)ceil(8*r));
        double total=PI*r*slices/2;
        if(slices<4096){
            total=0;
            for(int k=0;k<slices;k++){
                double z=(2*k+1.0)/slices-1;
                total+=2*r*sqrt(1-z*z);
            }
        }
        double value=light/total;
        int first=max(0,(int)floor((r-y-.5)*slices/(2*r)));
        int last=min(slices,(int)ceil((r-y+stride-.5)*slices/(2*r)));
        for(int k=first;k<last;k++){
            double z=(2*k+1.0)/slices-1;
            int j=(int)floor(y+r*z+.5);
            if(j<0||j>=stride)continue;
            double w=r*sqrt(1-z*z);
            double a=clamp(x+.5-w,0,stride),b=clamp(x+.5+w,0,stride);
            if(b<=a)continue;
            int row=j*stride;
            edge(row,a,value);
            edge(row,b,-value);
        }
    }
    private void edge(int row,double pos,double v){
        int i=(int)pos;
        if(i<stride)disks[row+i]+=(1-(pos-i))*v;
        if(i+1<stride)disks[row+i+1]+=(pos-i)*v;
    }
    double[] finish(){
        if(disks==null&&surface==null)return flux;
        if(disks!=null)for(int j=0;j<stride;j++){
            double sum=0;
            for(int i=0;i<stride;i++){
                int k=j*stride+i;
                sum+=disks[k];
                disks[k]=max(0,sum);
            }
        }
        if(disks==null)disks=surface;
        else if(surface!=null)for(int i=0;i<disks.length;i++)disks[i]+=surface[i];
        surface=null;
        double[] scratch=new double[disks.length];
        int half=min(stride-1,(int)ceil(6*sigma));
        double[] kernel=new double[half+1];
        for(int i=0;i<=half;i++)kernel[i]=cdf((i+.5)/sigma)-cdf((i-.5)/sigma);
        blurTranspose(disks,scratch,kernel);
        java.util.Arrays.fill(disks,0);
        blurTranspose(scratch,disks,kernel);
        for(int j=0;j<size;j++)for(int i=0;i<size;i++)flux[j*size+i]+=disks[(j+halo)*stride+i+halo];
        disks=null;
        return flux;
    }
    private void blurTranspose(double[] src,double[] dest,double[] kernel){
        for(int j=0;j<stride;j++)for(int i=0;i<stride;i++){
            double value=src[j*stride+i];
            if(value==0)continue;
            int end=min(stride,i+kernel.length);
            for(int k=max(0,i-kernel.length+1);k<end;k++)
                dest[k*stride+j]+=value*kernel[abs(i-k)];
        }
    }
}
