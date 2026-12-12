package moe.pentyum.evernight.agent.astro;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import static java.lang.Math.*;

/** Historical G ≤ 8 comparison for random heliocentric pointings. See docs/field-yield.md for assumptions. */
final class FieldYieldExperiment {
    private static final int TILE_DEG=3;
    private static final SystemModel.Site AXES=new SystemModel.Site(null,Vec.Y,Vec.X,Vec.Z);
    private record Star(Vec direction,double g){}
    private record Tile(Vec center,List<Star> stars){}
    private record Trial(String label,CatalogDetector detector,double limit,SplittableRandom random,int[] counts){}

    public static void main(String[] args)throws Exception{
        if(args.length<1||args.length>2)throw new IllegalArgumentException("Expected ra/dec/G TSV path and optional pointing count");
        int samples=args.length==2?Integer.parseInt(args[1]):10000;
        if(samples<1)throw new IllegalArgumentException("Expected a positive pointing count");
        var tiles=new TreeMap<Integer,Tile>();
        try(var in=Files.newBufferedReader(Path.of(args[0]))){
            for(String line;(line=in.readLine())!=null;){
                var fields=line.split("\t");
                double a=Double.parseDouble(fields[0]),d=Double.parseDouble(fields[1]);
                int x=(int)floor(a/TILE_DEG),y=(int)floor(d/TILE_DEG);
                var tile=tiles.computeIfAbsent(1000*x+y,key->new Tile(
                        Vec.polar(toRadians((x+.5)*TILE_DEG),toRadians((y+.5)*TILE_DEG)),new ArrayList<>()));
                tile.stars.add(new Star(Vec.polar(toRadians(a),toRadians(d)),Double.parseDouble(fields[2])));
            }
        }
        System.out.println("stars="+tiles.values().stream().mapToInt(e->e.stars.size()).sum()+" directions="+samples);
        var defaults=ObservatoryBusiness.DEFAULT;
        for(var t:defaults.telescopes())run(tiles.values(),samples,t.apertureMm(),t.fieldWidthDeg(),1,3600);
        run(tiles.values(),samples,ObservatoryBusiness.REFERENCE_APERTURE_MM,ObservationWorld.CLASSIC_FIELD_WIDTH_DEG,1,3600);
        run(tiles.values(),samples,defaults.surveyApertureMm(),defaults.surveyFieldWidthDeg(),defaults.surveyNoiseFactor(),defaults.surveyMaxSeconds());
    }

    private static void run(Collection<Tile> tiles,int n,double aperture,double width,double noise,double maxSeconds){
        double area=ObservatoryBusiness.collectingAreaRatio(aperture);
        var pointings=new SplittableRandom(144);
        var geometry=new int[n];
        var trials=new ArrayList<Trial>();
        for(double seeing:new double[]{ObservationRules.SEEING_MEDIAN.defaultValue(),0}){
            for(int seconds:new int[]{60,600,3600}){
                if(seconds>maxSeconds || (seeing==0 && seconds!=60))continue;
                var detector=new CatalogDetector(true,ObservationRules.FLUX_SIGMA.defaultValue()*noise,
                        seconds*area,Seeing.widthFactor(seeing,area));
                double legacyDepth=min(ObservationWorld.LEGACY_MAX_MAG,detector.limitingMagnitude());
                var label=String.format(Locale.ROOT,"seeing=%.1f %4ds G=%.3f",seeing,seconds,legacyDepth);
                trials.add(new Trial(label,detector,legacyDepth,new SplittableRandom(145+trials.size()),new int[n]));
            }
        }
        // A tile spans at most TILE_DEG from its centre along meridian then parallel.
        double cosBound=cos(atan(sqrt(2)*tan(toRadians(width/2)))+toRadians(TILE_DEG));
        for(int i=0;i<n;i++){
            double a=pointings.nextDouble()*360,d=toDegrees(asin(pointings.nextDouble()*2-1));
            var aim=Sky.pointing(AXES,a,d);
            var square=Sky.square(AXES,a,d,width);
            for(var tile:tiles){
                if(aim.dot(tile.center)<cosBound)continue;
                for(var star:tile.stars)if(square.accept(star.direction)){
                    if(star.g<=ObservationWorld.LEGACY_MAX_MAG)geometry[i]++;
                    // Measurement scatter can admit stars fainter than the nominal limit.
                    for(var trial:trials)if(trial.detector.measure(star.g,trial.limit,trial.random)!=null)trial.counts[i]++;
                }
            }
        }
        String key=aperture+"mm "+width+"deg ";
        summarize(key+"G<="+(int)ObservationWorld.LEGACY_MAX_MAG,geometry);
        for(var trial:trials)summarize(key+trial.label,trial.counts);
    }

    private static void summarize(String label,int[] counts){
        Arrays.sort(counts);
        int n=counts.length;
        System.out.printf(Locale.ROOT,"%s mean=%.4f p50=%d p90=%d empty=%.2f 3+=%.2f%n",label,
                Arrays.stream(counts).average().orElseThrow(),counts[n/2],counts[n*9/10],
                100.0*Arrays.stream(counts).filter(k->k==0).count()/n,100.0*Arrays.stream(counts).filter(k->k>=3).count()/n);
    }
}
