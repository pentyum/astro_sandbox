package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import org.springframework.jdbc.core.JdbcTemplate;

/** Stored in the same transaction as the step. No giant packet or connection held during a download. */
final class ImageStore {
    private static final int PART_BYTES=1024*1024;
    private ImageStore(){}

    static void save(JdbcTemplate db,String run,int step,byte[] data){
        for(int offset=0;offset<data.length;offset+=PART_BYTES){
            db.update("INSERT INTO observatory_image(run_id,step_no,part,data) VALUES(?,?,?,?)",
                    run,step,offset/PART_BYTES,Arrays.copyOfRange(data,offset,Math.min(offset+PART_BYTES,data.length)));
        }
    }
    static void write(JdbcTemplate db,String run,int step,int bytes,OutputStream out)throws IOException{
        for(int offset=0;offset<bytes;offset+=PART_BYTES){
            byte[] block=db.queryForObject("SELECT data FROM observatory_image WHERE run_id=? AND step_no=? AND part=?",
                    byte[].class,run,step,offset/PART_BYTES);
            if(block==null||block.length!=Math.min(PART_BYTES,bytes-offset))throw new IOException("FITS 数据块不完整");
            out.write(block);
        }
    }
}
