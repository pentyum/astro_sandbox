package moe.pentyum.evernight.agent.astro;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.FloatBuffer;
import javax.imageio.ImageIO;
import static java.lang.Math.*;

/** A logarithmic grayscale preview of the archived exposure. */
record ReplayImage(int size,int saturatedPixels,double blackJy,double whiteJy,byte[] png) {
    private static final int SIDE=720;

    static ReplayImage from(Measurement.Image info,byte[] fits)throws IOException{
        if(info.width()!=ImageDetector.SIZE||info.height()!=ImageDetector.SIZE)
            throw new IOException("不支持的观测图像尺寸");
        return preview(FitsImage.science(fits),info.width(),SIDE,info.jyPerElectron()*info.readNoiseElectrons(),info.saturatedPixels());
    }

    static ReplayImage preview(FloatBuffer pixels,int size,int side,double noiseJy,int saturated)throws IOException{
        // Preserve subpixel stars when fitting the full field to the video height.
        // FITS row 1 is at the bottom. Ignore invalid pixels before taking any maxima.
        float[] peaks=new float[side*side];
        double high=0;
        for(int y=0;y<size;y++){
            int row=(side-1-y*side/size)*side;
            for(int x=0;x<size;x++){
                float value=pixels.get();
                if(!(value>0)||!Float.isFinite(value))continue;
                int dest=row+x*side/size;
                peaks[dest]=max(peaks[dest],value);
                high=max(high,value);
            }
        }
        // Suppress the read-noise floor and display at most three decades below the peak.
        double low=max(3*noiseJy,high/1000);
        var image=new BufferedImage(side,side,BufferedImage.TYPE_BYTE_GRAY);
        byte[] gray=((DataBufferByte)image.getRaster().getDataBuffer()).getData();
        if(high>low){
            double range=log(high/low);
            for(int i=0;i<gray.length;i++)
                if(peaks[i]>low)gray[i]=(byte)round(255*log(peaks[i]/low)/range);
        }
        var bytes=new ByteArrayOutputStream();
        ImageIO.write(image,"png",bytes);
        return new ReplayImage(size,saturated,low,high,bytes.toByteArray());
    }
}
