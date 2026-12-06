package moe.pentyum.evernight.agent.astro;

import java.util.Random;
import org.junit.jupiter.api.Test;
import static java.lang.Math.*;
import static org.junit.jupiter.api.Assertions.*;

class AstrometricNoiseTest {
    @Test void isotropicAtZenithHorizonAndAcrossNorth(){
        double sigma=3.5;
        for(double altitude:new double[]{0,60,90}){
            double az=359.999;
            var ray=Vec.polar(az*Vec.RAD,altitude*Vec.RAD);
            var east=Vec.polar(az*Vec.RAD+PI/2,0);var north=ray.cross(east);
            var rng=new Random(142);double ee=0,nn=0,en=0;
            int n=6000;
            for(int i=0;i<n;i++){
                var m=AstrometricNoise.sample(az,altitude,sigma,rng);
                assertTrue(m.az()>=0&&m.az()<360&&abs(m.alt())<=90);
                var v=Vec.polar(m.az()*Vec.RAD,m.alt()*Vec.RAD);
                double e=v.dot(east)*3600/Vec.RAD,h=v.dot(north)*3600/Vec.RAD;
                ee+=e*e;nn+=h*h;en+=e*h;
            }
            assertEquals(sigma,sqrt(ee/n),.13);assertEquals(sigma,sqrt(nn/n),.13);
            assertEquals(0,en/n,.5);
        }
        assertEquals(new AstrometricNoise.Position(31,90),AstrometricNoise.sample(31,90,0,null));
    }
}
