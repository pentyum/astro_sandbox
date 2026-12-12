package moe.pentyum.evernight.agent.astro;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.FloatBuffer;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReplayImageTest {
    private static int[] pixels(ReplayImage frame)throws IOException{
        var raster=ImageIO.read(new ByteArrayInputStream(frame.png())).getRaster();
        return raster.getPixels(0,0,raster.getWidth(),raster.getHeight(),(int[])null);
    }

    @Test void logScaleFlipsFitsRowsAndKeepsInvalidPixelsBlack()throws Exception{
        var data=new float[]{
                1,10,100,1000,
                0,-1,Float.NaN,Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY,.25f,0,0,
                1000,1,1,1};
        var frame=ReplayImage.preview(FloatBuffer.wrap(data),4,4,0,1);
        assertEquals(1,frame.blackJy());
        assertEquals(1000,frame.whiteJy());
        assertEquals(1,frame.saturatedPixels());
        assertArrayEquals(new int[]{255,0,0,0, 0,0,0,0, 0,0,0,0, 0,85,170,255},pixels(frame));
    }

    @Test void binningPreservesStarsAndIgnoresNonFiniteNeighbors()throws Exception{
        var data=new float[16];
        data[0]=Float.POSITIVE_INFINITY;
        data[1]=300;
        data[3]=3;
        data[15]=30;
        var frame=ReplayImage.preview(FloatBuffer.wrap(data),4,2,1,0);
        assertEquals(3,frame.blackJy());
        assertEquals(300,frame.whiteJy());
        assertArrayEquals(new int[]{0,128,255,0},pixels(frame));
    }

    @Test void darkOrNoisyEmptyFieldsAreBlack()throws Exception{
        for(float signal:new float[]{0,Float.NaN,Float.POSITIVE_INFINITY,-1,2,3}){
            var frame=ReplayImage.preview(FloatBuffer.wrap(new float[]{signal}),1,1,1,0);
            assertTrue(frame.whiteJy()<=frame.blackJy());
            assertArrayEquals(new int[]{0},pixels(frame));
        }
    }
}
