package moe.pentyum.evernight.agent.astro;

import java.util.ArrayList;
import java.util.List;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.Vec.*;

/** Conservative sky preselection. The actual measurement uses the tracked field at each time sample. */
final class GaiaFootprint {
    // Gaia DR3 encodes the approximate ICRS position as a nested order-12 pixel above bit 34.
    private static final int MAX_ORDER=8;
    private static final int[] LONGITUDE={1,3,5,7,0,2,4,6,1,3,5,7};
    // The in-memory catalogue already contains the 25 pc neighbourhood.
    static final double NEAR_PC=25;
    record Range(long from,long until){}
    private final Vec far,near,tangent,normal;
    private final double radius;
    private final List<Range> ranges=new ArrayList<>();

    private GaiaFootprint(Vec aim,Vec position,double halfAngle,double padding){
        far=aim.unit();
        Vec across=position.sub(far.mul(far.dot(position)));
        double ratio=min(1,across.len()/NEAR_PC);
        tangent=across.len()<1e-12?ZERO:across.unit();
        normal=far.cross(tangent);
        // At distance r, the catalogue direction is shifted toward the observer by
        // asin(|position perpendicular to ray|/r). Cover the full arc, not just its ends.
        near=far.mul(sqrt(1-ratio*ratio)).add(tangent.mul(ratio));
        radius=halfAngle*(1+position.len()/NEAR_PC)+padding;
    }

    static List<Range> cover(Vec aim,Vec position,double width,double t,double seconds){
        double halfAngle=atan(sqrt(2)*tan(width*RAD/2));
        // Include ID quantisation / old source positions, proper motion since J2016,
        // differential light time, and changes in aberration over the shutter interval.
        double years=abs(t/YEAR-16)+seconds/YEAR+position.len()*PC_KM/C/YEAR;
        double margin=(.10+12*years/3600)*RAD;
        var footprint=new GaiaFootprint(aim,position,halfAngle,margin);
        for(int face=0;face<12;face++)footprint.visit(face,0,0,0,face);
        return footprint.ranges;
    }

    private double distance(Vec center){
        double along=center.dot(tangent);
        if(along>0 && normal.dot(near.cross(center))<=0)
            return asin(min(1,abs(center.dot(normal))));
        return acos(clamp(max(far.dot(center),near.dot(center)),-1,1));
    }

    private void visit(int face,int order,int x,int y,long prefix){
        int n=1<<order;
        double dist=distance(center(face,n,x,y));
        // Outward-rounded cell bound, larger than the greatest centre-to-corner distance.
        double bound=1.3/n;
        if(dist>radius+bound)return;
        if(order<MAX_ORDER && dist+bound>radius){
            for(int k=0;k<4;k++)visit(face,order+1,2*x+(k&1),2*y+(k>>1),4*prefix+k);
            return;
        }
        int shift=35+2*(12-order);
        long from=prefix<<shift,until=(prefix+1)<<shift;
        if(!ranges.isEmpty() && ranges.getLast().until==from)from=ranges.removeLast().from;
        ranges.add(new Range(from,until));
    }

    // Inverse HEALPix NESTED face coordinates. Convert to the game's Galactic axes once per cell.
    private static Vec center(int face,int n,int x,int y){
        int ring=(2+face/4)*n-x-y-1;
        int nr=min(n,min(ring,4*n-ring));
        double z=ring<n?1-nr*(double)nr/(3.0*n*n):
                ring>3*n?-1+nr*(double)nr/(3.0*n*n):(2*n-ring)*(2.0/(3*n));
        double phi=(LONGITUDE[face]+(x-y)/(double)nr)*PI/4;
        return gal(polar(phi,asin(z)));
    }
}
