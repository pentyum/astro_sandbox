package moe.pentyum.evernight.agent.astro;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import static java.lang.Math.*;
import static moe.pentyum.evernight.agent.astro.CatalogDetector.Band;
import static moe.pentyum.evernight.agent.astro.Vec.*;

/** Read a bounded set of Gaia rows once per shutter, without growing the resident catalogue. */
@Service
final class GaiaCatalogue {
    private static final String COLUMNS="""
        SELECT g.source_id AS star_key,g.ref_epoch AS epoch_jy,g.ra AS ra_deg,g.`dec` AS dec_deg,
               g.parallax AS plx_mas,g.pmra,g.pmdec,g.radial_velocity AS rv,g.phot_g_mean_mag AS g,
               p.phot_bp_mean_mag AS bp,p.phot_rp_mean_mag AS rp,p.azero_gspphot AS a0,p.ag_gspphot AS ag,
               p.abp_gspphot AS abp,p.arp_gspphot AS arp,p.ebpminrp_gspphot AS reddening,
               NULL AS hip_id,NULL AS spec,NULL AS v_mag,NULL AS teff,NULL AS radius_solar,NULL AS mass_solar,0 AS host_ok
        """;
    private static final String BY_G=" FROM gaia_source g FORCE INDEX (PRIMARY) LEFT JOIN gaia_photometry p ON p.source_id=g.source_id ";
    private static final String BY_COLOUR=" FROM gaia_photometry p FORCE INDEX (PRIMARY) STRAIGHT_JOIN gaia_source g ON g.source_id=p.source_id ";
    private static final int RANGES_PER_QUERY=64;
    private static final int PAGE_SIZE=4096;
    private static final double RESIDENT_G=9;
    private final JdbcTemplate db;
    private final Stars stars;
    private final boolean enabled;
    private final int maxCandidates,querySeconds;

    GaiaCatalogue(JdbcTemplate db,Stars stars,Environment env){
        this.db=db;
        this.stars=stars;
        maxCandidates=env.getProperty("ASTRO_GAIA_CANDIDATES",Integer.class,50000);
        if(maxCandidates<1)throw new IllegalArgumentException("ASTRO_GAIA_CANDIDATES 须为正数");
        querySeconds=env.getProperty("ASTRO_GAIA_QUERY_SECONDS",Integer.class,45);
        if(querySeconds<1)throw new IllegalArgumentException("ASTRO_GAIA_QUERY_SECONDS 须为正数");
        int tables=db.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables
                WHERE table_schema=DATABASE() AND table_name IN ('gaia_source','gaia_photometry')""",Integer.class);
        enabled=env.getProperty("ASTRO_GAIA_FULL",Boolean.class,tables==2);
        if(enabled && tables!=2)throw new IllegalStateException("完整 Gaia DR3 需要 gaia_source 和 gaia_photometry");
        if(!enabled)System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                "未启用完整 Gaia DR3，观测只使用常驻工作星表");
    }

    static Long sourceId(String key){
        if(key==null||key.isEmpty()||key.length()>19||key.charAt(0)=='0')return null;
        for(int i=0;i<key.length();i++)if(key.charAt(i)<'0'||key.charAt(i)>'9')return null;
        try{return Long.valueOf(key);}catch(NumberFormatException invalid){return null;}
    }

    Stars.Star find(String key){
        if(key==null)return null;
        var known=stars.keys.get(key);
        if(known!=null||!enabled||stars.motion.aliases.containsKey(key))return known;
        Long id=sourceId(key);
        if(id==null)return null;
        var found=db.query(COLUMNS+BY_G+"WHERE g.source_id=? AND g.phot_g_mean_mag IS NOT NULL",
                (rs,n)->Stars.readStar(rs),id);
        return found.isEmpty()?null:found.getFirst();
    }

    List<Stars.Star> candidates(Stars.Eye eye,Vec aim,double width,double t,double seconds,
                               Band band,double limit,boolean scatter){
        // Gaia DR3 has no measured Johnson V. Do not manufacture it from a colour transform.
        if(!enabled||band==Band.V)return stars.all;
        double distance=eye.p().len();
        // Source magnitudes here are catalogue values, not the final observer-frame cut.
        // Include up-scatter, the greatest distance brightening outside 25 pc, and dust variation.
        double brightening=-5*log10(1-distance/GaiaFootprint.NEAR_PC);
        double faint=limit+(scatter?2.5:0)+brightening+(eye.dustOrigin().len()>1e-10?2.5:0)+.05;
        if(band==Band.G && faint<=RESIDENT_G)return stars.all;
        Vec direction=aberrate(aim,eye.v().mul(-1));
        var ranges=GaiaFootprint.cover(direction,eye.p(),width,t,seconds);
        var result=new ArrayList<Stars.Star>();
        double diagonal=atan(sqrt(2)*tan(width*RAD/2));
        double edge=cos(diagonal+.1*RAD);
        double epoch=t+seconds/2;
        RowCallbackHandler collect=rs->{
            String key=rs.getString("star_key");
            if(stars.keys.containsKey(key)||stars.motion.aliases.containsKey(key))return;
            var star=Stars.readStar(rs);
            // Reject coarse tiles and off-axis parts of the parallax arc before integration.
            Vec ray=Double.isFinite(star.d)?Stars.emission(star,eye,epoch).offsetPc().unit():
                    star.u.add(star.proper.mul(epoch+(2000-star.epoch)*YEAR)).unit();
            if(ray.dot(direction)<edge)return;
            if(result.size()>=maxCandidates)
                throw Validation.bad("本次天区的 Gaia 候选源过多，请用 --mag 收紧本次筛选或缩短曝光");
            result.add(star);
        };
        // A sparse selection can still scan many rows. All ranges and pages share one budget.
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(querySeconds);
        try{
            for(int first=0;first<ranges.size();first+=RANGES_PER_QUERY){
                var batch=ranges.subList(first,min(ranges.size(),first+RANGES_PER_QUERY));
                read(batch,band,faint,deadline,collect);
            }
        }catch(QueryTimeoutException timeout){
            throw timedOut(timeout);
        }
        if(result.isEmpty())return stars.all;
        result.addAll(stars.all);
        return result;
    }

    private static ResponseStatusException timedOut(Throwable cause){
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Gaia 天区检索超时，未保存本次曝光，请稍后重试",cause);
    }

    private void read(List<GaiaFootprint.Range> ranges,Band band,double faint,long deadline,RowCallbackHandler handler){
        boolean g=band==Band.G;
        String id=g?"g.source_id":"p.source_id";
        String magnitude=g?"g.phot_g_mean_mag":band==Band.BP?"p.phot_bp_mean_mag":"p.phot_rp_mean_mag";
        String predicate="("+id+">=? AND "+id+"<?)";
        String sql=COLUMNS+(g?BY_G:BY_COLOUR)+"WHERE g.phot_g_mean_mag IS NOT NULL AND "+magnitude+
                (Double.isFinite(faint)?"<=?":" IS NOT NULL")+" AND ("+
                String.join(" OR ",Collections.nCopies(ranges.size(),predicate))+") AND "+id+">=? ORDER BY "+id+" LIMIT "+PAGE_SIZE;
        // Bound each MySQL result even when a zero-noise field has no finite magnitude cut.
        long next=ranges.getFirst().from();
        while(next<ranges.getLast().until()){
            long lower=next;
            next=db.query(connection->{
                long remaining=deadline-System.nanoTime();
                if(remaining<=0)throw timedOut(null);
                var statement=connection.prepareStatement(sql);
                statement.setQueryTimeout((int)ceilDiv(remaining,1_000_000_000L));
                statement.setFetchSize(512);
                int i=1;
                if(Double.isFinite(faint))statement.setDouble(i++,faint);
                for(var range:ranges){
                    statement.setLong(i++,range.from());
                    statement.setLong(i++,range.until());
                }
                statement.setLong(i,lower);
                return statement;
            },rs->{
                int count=0;
                long last=lower;
                while(rs.next()){
                    last=rs.getLong("star_key");
                    handler.processRow(rs);
                    count++;
                }
                if(deadline-System.nanoTime()<=0)throw timedOut(null);
                return count==PAGE_SIZE?last+1:Long.MAX_VALUE;
            });
        }
    }
}
