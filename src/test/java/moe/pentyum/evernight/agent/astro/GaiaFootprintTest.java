package moe.pentyum.evernight.agent.astro;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

class GaiaFootprintTest {
    @Test void rangesAreSortedAndIncludeTheParallaxArcAcrossTheMeridian(){
        long source=2738614363615548032L;
        var direction=gal(polar(.0265975657*RAD,1.331967851*RAD));
        var location=gal(Y).mul(10);
        for(double parsecs:new double[]{25,50,312.65,10000}){
            var aim=direction.mul(parsecs).sub(location).unit();
            var ranges=GaiaFootprint.cover(aim,location,1,0,3600);
            long end=-1;
            for(var r:ranges){
                assertTrue(end<r.from() && r.from()<r.until());
                end=r.until();
            }
            assertTrue(ranges.stream().anyMatch(r->r.from()<=source && source<r.until()));
            assertTrue(ranges.stream().mapToLong(r->r.until()-r.from()).sum()<(12L<<59)/100);
        }
        assertFalse(GaiaFootprint.cover(direction.mul(-1),ZERO,1,0,60).stream()
                .anyMatch(r->r.from()<=source && source<r.until()));
    }

    @Test void northAndSouthPolarPixelsAreIncluded(){
        var north=GaiaFootprint.cover(gal(Z),ZERO,1,0,60);
        var south=GaiaFootprint.cover(gal(Z.mul(-1)),ZERO,1,0,60);
        for(int face=0;face<4;face++){
            long n=((face+1L)<<59)-1, s=(face+8L)<<59;
            assertTrue(north.stream().anyMatch(r->r.from()<=n && n<r.until()));
            assertTrue(south.stream().anyMatch(r->r.from()<=s && s<r.until()));
        }
    }
}
