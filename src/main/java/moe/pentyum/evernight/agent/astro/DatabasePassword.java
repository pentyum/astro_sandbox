package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.*;
import org.springframework.core.env.Environment;

final class DatabasePassword {
    private DatabasePassword(){}

    static String read(Environment env)throws IOException{
        String supplied=env.getProperty("ASTRO_DB_PASSWORD");
        if(supplied!=null)return supplied;
        Path home=Path.of(System.getProperty("user.home"),".config","astro-observatory","database-password");
        String configured=env.getProperty("ASTRO_DB_PASSWORD_FILE");
        Path file=configured!=null?Path.of(configured):Files.notExists(home)?Path.of("astro_mysql_pw.txt"):home;
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))
            throw new IOException("数据库口令须为普通文件，请检查 ASTRO_DB_PASSWORD_FILE");
        if(Files.getFileAttributeView(file,PosixFileAttributeView.class)!=null){
            var permissions=Files.getPosixFilePermissions(file,LinkOption.NOFOLLOW_LINKS);
            if(permissions.stream().anyMatch(p->!p.name().startsWith("OWNER_")))
                throw new IOException("请将数据库口令文件权限设为 0600");
        }
        try(var input=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){
            return new String(input.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).stripTrailing();
        }
    }
}
