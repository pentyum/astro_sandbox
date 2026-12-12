package moe.pentyum.evernight.agent.astro;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import static java.lang.Math.*;

/** One calibrated science array and one co-registered 8-bit data-quality plane. */
final class FitsImage {
    private static final int BLOCK=2880;
    private static int padded(int size){return ceilDiv(size,BLOCK)*BLOCK;}
    private final ByteBuffer data;
    private final int pixels,mask;
    private int saturated;

    FitsImage(ImageDetector.Camera c){
        int n=ImageDetector.SIZE;
        double step=c.pixelScale()/3600;
        var geometry=new Header()
                .add("CTYPE1","LINEAR").add("CTYPE2","LINEAR")
                .add("CUNIT1","deg").add("CUNIT2","deg")
                .add("CRPIX1",(n+1)*.5).add("CRPIX2",(n+1)*.5)
                .add("CRVAL1",0).add("CRVAL2",0)
                .add("CDELT1",step).add("CDELT2",step);
        var primary=new Header().add("SIMPLE",true).array(-32,n).add("EXTEND",true)
                .add("BUNIT","Jy","calibrated flux density per pixel")
                .add("FILTER",c.band().name()).add("EXPTIME",c.seconds(),"s")
                .add("TSTART",c.start(),"simulation seconds from J2000")
                .add("APERTURE",c.aperture(),"mm")
                .add("FOVDEG",c.pointing().fieldWidthDeg(),"full angular side")
                .add("AZCENTER",c.pointing().az(),"deg at shutter open, +X increases az")
                .add("ALTCENT",c.pointing().alt(),"deg at shutter open, +Y increases alt")
                .add("PIXSCALE",c.pixelScale(),"arcsec/pixel at field center")
                .add("PSFFWHM",c.fwhm(),"pixels, before pixel integration")
                .add("ZPFLUX",c.zeroJy(),"Jy at native magnitude 0")
                .add("MAGZP",2.5*log10(c.zeroJy()),"m = MAGZP - 2.5 log10(sum Jy)")
                .add("JYPERE",c.jyPerElectron(),"Jy per electron")
                .add("RDNOISE",c.noise()?c.readNoise():0,"electrons rms/pixel")
                .add("FULLWELL",ImageDetector.FULL_WELL,"electrons before readout")
                .add("NOISE",c.noise());
        if(c.seeing()!=null)primary.add("SEEING",c.seeing(),"arcsec");
        var dq=new Header().add("XTENSION","IMAGE   ").array(8,n).add("PCOUNT",0).add("GCOUNT",1)
                .add("EXTNAME","DQ").add("DQBIT0","SATURATE","1 = full well reached before readout");
        byte[] first=primary.end(geometry),second=dq.end(geometry);
        pixels=first.length;
        int extension=pixels+padded(n*n*Float.BYTES);
        mask=extension+second.length;
        data=ByteBuffer.allocate(mask+padded(n*n));
        data.put(first).position(extension).put(second);
    }
    void set(int index,double flux,boolean clipped){
        data.putFloat(pixels+index*Float.BYTES,(float)flux);
        if(clipped){data.put(mask+index,(byte)1);saturated++;}
    }
    int saturated(){return saturated;}
    byte[] bytes(){return data.array();}

    /** Read the calibrated primary plane of our own verified float32 product, excluding the DQ extension. */
    static FloatBuffer science(byte[] fits){
        int length=ImageDetector.SIZE*ImageDetector.SIZE*Float.BYTES;
        for(int card=0;card+80<=fits.length-length;card+=80){
            if(fits[card]=='E' && new String(fits,card,8,StandardCharsets.US_ASCII).equals("END     ")){
                int offset=padded(card+80);
                return ByteBuffer.wrap(fits,offset,length).asFloatBuffer().asReadOnlyBuffer();
            }
        }
        throw new IllegalArgumentException("无效的观测图像主数组");
    }

    private static final class Header {
        private final StringBuilder text=new StringBuilder();
        Header array(int type,int n){
            return add("BITPIX",type).add("NAXIS",2).add("NAXIS1",n).add("NAXIS2",n);
        }
        Header add(String key,Object value){return add(key,value,"");}
        Header add(String key,Object value,String note){
            String v=value instanceof Boolean b?(b?"T":"F"):value.toString();
            if(value instanceof String)v="'"+v+"'";
            else if(value instanceof Double d){
                if(!Double.isFinite(d))throw new IllegalArgumentException("Nonfinite FITS value for "+key);
                v=String.format(java.util.Locale.ROOT,"%.12G",d);
            }
            String card=String.format(java.util.Locale.ROOT,"%-8s= "+(value instanceof String?"%-20s":"%20s"),key,v);
            if(!note.isEmpty())card+=" / "+note;
            if(key.length()>8||card.length()>80)throw new IllegalArgumentException("Invalid FITS card "+key);
            text.append(card).append(" ".repeat(80-card.length()));
            return this;
        }
        byte[] end(Header geometry){
            String cards=text.toString()+geometry.text+"END";
            byte[] header=new byte[padded(cards.length())];
            Arrays.fill(header,(byte)' ');
            System.arraycopy(cards.getBytes(StandardCharsets.US_ASCII),0,header,0,cards.length());
            return header;
        }
    }
}
