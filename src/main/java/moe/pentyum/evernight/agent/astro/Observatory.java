package moe.pentyum.evernight.agent.astro;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import javax.sql.DataSource;
import moe.pentyum.evernight.agent.media.VisualIdentityLibrary;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

@SpringBootApplication
public class Observatory {
    public static void main(String[] args){SpringApplication.run(Observatory.class,args);}
    @Bean VisualIdentityLibrary visualIdentityLibrary(ReplayFiles files){return new VisualIdentityLibrary(files.root,java.util.List.of("gemma","meta"));}
    @Bean DataSource dataSource(Environment env) throws IOException {
        HikariConfig c=new HikariConfig();
        c.setJdbcUrl(env.getProperty("ASTRO_DB_URL","jdbc:mysql://127.0.0.1:3306/astro_gaia?useCursorFetch=true&defaultFetchSize=8000&allowPublicKeyRetrieval=true"));
        c.setUsername(env.getProperty("ASTRO_DB_USER","astro"));
        String pass=env.getProperty("ASTRO_DB_PASSWORD");
        if(pass==null) pass=Files.readString(Path.of(env.getProperty("ASTRO_DB_PASSWORD_FILE","astro_mysql_pw.txt"))).stripTrailing();
        c.setPassword(pass);c.setMaximumPoolSize(5);
        return new HikariDataSource(c);
    }
}
