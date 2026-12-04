package moe.pentyum.evernight.agent.astro;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import jakarta.servlet.http.*;
import org.springframework.core.env.Environment;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
final class Accounts {
    record User(long id,String username,boolean admin) {}
    record Agent(long userId,String keyId) {}
    record Key(String id,String name,boolean isDefault) {}
    static final long INITIAL_ADMIN=1;
    private static final SecureRandom RANDOM=new SecureRandom();
    private static final Base64.Encoder B64=Base64.getUrlEncoder().withoutPadding();
    private static final String SESSION="observatory.account";
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final SecretKeySpec master;
    private final String dummyHash;

    Accounts(JdbcTemplate db,TransactionTemplate tx,Environment env)throws IOException{
        this.db=db;this.tx=tx;
        Path dir=Path.of(env.getProperty("ASTRO_ACCOUNT_HOME",Path.of(System.getProperty("user.home"),".config","astro-observatory","accounts").toString()));
        Files.createDirectories(dir,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        dummyHash=passwordHash(token());
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_account (
            id BIGINT PRIMARY KEY AUTO_INCREMENT,username VARCHAR(64) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL UNIQUE,
            password_hash VARCHAR(200) CHARACTER SET ascii NOT NULL,admin BOOLEAN NOT NULL DEFAULT FALSE,
            default_key CHAR(36) CHARACTER SET ascii,created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP) ENGINE=InnoDB""");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_api_key (
            id CHAR(36) CHARACTER SET ascii PRIMARY KEY,user_id BIGINT NOT NULL,name VARCHAR(80) NOT NULL,
            digest BINARY(32) NOT NULL UNIQUE,ciphertext VARBINARY(256) NOT NULL,created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP(6),
            FOREIGN KEY(user_id) REFERENCES observatory_account(id)) ENGINE=InnoDB""");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_signup_invite (
            digest BINARY(32) PRIMARY KEY,issuer BIGINT NOT NULL,created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
            used_by BIGINT,FOREIGN KEY(issuer) REFERENCES observatory_account(id),FOREIGN KEY(used_by) REFERENCES observatory_account(id)) ENGINE=InnoDB""");
        Path masterFile=dir.resolve("encryption-key");
        if(Files.notExists(masterFile)&&db.queryForObject("SELECT EXISTS(SELECT 1 FROM observatory_api_key)",Boolean.class))
            throw new IOException("已有平台密钥，请恢复账号目录中的 encryption-key");
        master=new SecretKeySpec(Base64.getUrlDecoder().decode(privateValue(masterFile)),"AES");
        if(db.queryForObject("SELECT COUNT(*) FROM observatory_account WHERE id=1",Integer.class)==0)
            db.update("INSERT IGNORE INTO observatory_account(id,username,password_hash,admin) VALUES(1,'admin',?,TRUE)",passwordHash(privateValue(dir.resolve("initial-admin-password"))));
    }
    private static byte[] random(int n){byte[] b=new byte[n];RANDOM.nextBytes(b);return b;}
    private static String token(){return B64.encodeToString(random(32));}
    private static String privateValue(Path file)throws IOException{
        if(Files.notExists(file)){
            Path temp=Files.createTempFile(file.getParent(),".init-",null,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            try{Files.writeString(temp,token()+"\n");try{Files.createLink(file,temp);}catch(FileAlreadyExistsException concurrent){}}
            finally{Files.deleteIfExists(temp);}
        }
        return Files.readString(file).strip();
    }
    private static byte[] derive(String password,byte[] salt){
        var spec=new PBEKeySpec(password.toCharArray(),salt,600000,256);
        try{return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();}
        catch(GeneralSecurityException e){throw new IllegalStateException(e);}finally{spec.clearPassword();}
    }
    private static String passwordHash(String password){
        byte[] salt=random(16);
        return B64.encodeToString(salt)+"."+B64.encodeToString(derive(password,salt));
    }
    private byte[] crypt(boolean encrypt,String id,long uid,byte[] data){
        try{
            byte[] nonce=encrypt?random(12):Arrays.copyOf(data,12);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(encrypt?Cipher.ENCRYPT_MODE:Cipher.DECRYPT_MODE,master,new GCMParameterSpec(128,nonce));
            cipher.updateAAD((uid+"/"+id).getBytes(StandardCharsets.US_ASCII));
            if(!encrypt)return cipher.doFinal(data,12,data.length-12);
            byte[] body=cipher.doFinal(data),out=Arrays.copyOf(nonce,12+body.length);
            System.arraycopy(body,0,out,12,body.length);return out;
        }catch(GeneralSecurityException e){throw new IllegalStateException("无法读取平台密钥",e);}
    }
    static User current(HttpSession session){
        try{return session==null?null:(User)session.getAttribute(SESSION);}catch(IllegalStateException e){return null;}
    }
    static User require(HttpServletRequest req){
        User user=current(req.getSession(false));if(user==null)throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"请先登录");return user;
    }
    static void signIn(HttpServletRequest req,User user){
        var old=req.getSession(false);if(old!=null)old.invalidate();req.getSession(true).setAttribute(SESSION,user);
    }
    User authenticate(String username,String password){
        if(username==null||!username.matches("[A-Za-z0-9_.-]{2,64}")||password==null||password.length()>256)return null;
        var rows=db.queryForList("SELECT id,username,admin,password_hash FROM observatory_account WHERE username=?",username);
        var row=rows.isEmpty()?null:rows.get(0);
        String encoded=row==null?dummyHash:(String)row.get("password_hash");
        var parts=encoded.split("\\.");byte[] actual=derive(password,Base64.getUrlDecoder().decode(parts[0]));
        if(!MessageDigest.isEqual(actual,Base64.getUrlDecoder().decode(parts[1]))||row==null)return null;
        return new User(((Number)row.get("id")).longValue(),(String)row.get("username"),Boolean.TRUE.equals(row.get("admin"))||Integer.valueOf(1).equals(row.get("admin")));
    }
    User signup(String username,String password,String invite){
        if(username==null||!username.matches("[A-Za-z0-9_.-]{2,64}"))throw WorldFactory.bad("用户名须为 2～64 位字母、数字、点、下划线或连字符");
        if(password==null||password.length()<10||password.length()>256)throw WorldFactory.bad("密码长度须为 10～256 个字符");
        if(invite==null||invite.length()>100)throw WorldFactory.bad("邀请码无效或已使用");
        return tx.execute(t->{
            byte[] digest=RunJournal.hash(invite.strip());
            if(db.queryForList("SELECT issuer FROM observatory_signup_invite WHERE digest=? AND used_by IS NULL FOR UPDATE",Long.class,digest).isEmpty())
                throw WorldFactory.bad("邀请码无效或已使用");
            try{db.update("INSERT INTO observatory_account(username,password_hash) VALUES(?,?)",username,passwordHash(password));}
            catch(DuplicateKeyException e){throw WorldFactory.bad("用户名已使用");}
            long uid=db.queryForObject("SELECT id FROM observatory_account WHERE username=?",Long.class,username);
            db.update("UPDATE observatory_signup_invite SET used_by=? WHERE digest=?",uid,digest);
            return new User(uid,username,false);
        });
    }
    String issueInvite(User user){
        if(!user.admin())throw forbidden();
        String code=token();db.update("INSERT INTO observatory_signup_invite(digest,issuer) VALUES(?,?)",RunJournal.hash(code),user.id());return code;
    }
    List<Map<String,Object>> users(){return db.queryForList("SELECT id,username FROM observatory_account ORDER BY username");}
    List<Key> keys(long user){
        return db.query("SELECT k.id,k.name,k.id=a.default_key FROM observatory_api_key k JOIN observatory_account a ON a.id=k.user_id WHERE a.id=? ORDER BY k.created_at,k.id",
            (r,n)->new Key(r.getString(1),r.getString(2),r.getBoolean(3)),user);
    }
    private void lock(long uid){db.queryForObject("SELECT id FROM observatory_account WHERE id=? FOR UPDATE",Long.class,uid);}
    Key createKey(long uid,String name){
        if(name==null||name.isBlank()||name.strip().length()>80)throw WorldFactory.bad("请填写 1～80 字的密钥名称");
        String id=UUID.randomUUID().toString(),secret="astro_"+token();
        return tx.execute(t->{lock(uid);
            db.update("INSERT INTO observatory_api_key(id,user_id,name,digest,ciphertext) VALUES(?,?,?,?,?)",id,uid,name.strip(),RunJournal.hash(secret),crypt(true,id,uid,secret.getBytes(StandardCharsets.US_ASCII)));
            boolean first=db.update("UPDATE observatory_account SET default_key=? WHERE id=? AND default_key IS NULL",id,uid)>0;
            return new Key(id,name.strip(),first);
        });
    }
    private void requireKey(long uid,String id){
        if(db.queryForObject("SELECT COUNT(*) FROM observatory_api_key WHERE user_id=? AND id=?",Integer.class,uid,id)==0)throw missing();
    }
    void setDefault(long uid,String id){tx.executeWithoutResult(t->{lock(uid);requireKey(uid,id);db.update("UPDATE observatory_account SET default_key=? WHERE id=?",id,uid);});}
    void deleteKey(long uid,String id){tx.executeWithoutResult(t->{lock(uid);requireKey(uid,id);
        db.update("DELETE FROM observatory_api_key WHERE id=? AND user_id=?",id,uid);
        db.update("UPDATE observatory_account SET default_key=(SELECT id FROM observatory_api_key WHERE user_id=? ORDER BY created_at,id LIMIT 1) WHERE id=? AND default_key=?",uid,uid,id);
    });}
    String secret(long uid,String id){
        var rows=db.queryForList("SELECT ciphertext FROM observatory_api_key WHERE user_id=? AND id=?",byte[].class,uid,id);
        if(rows.isEmpty())throw missing();return new String(crypt(false,id,uid,rows.get(0)),StandardCharsets.US_ASCII);
    }
    Agent agent(String header){
        String raw=RunJournal.bearer(header);
        if(raw.matches("astro_[A-Za-z0-9_-]{43}")){
            var rows=db.query("SELECT user_id,id FROM observatory_api_key WHERE digest=?",(r,n)->new Agent(r.getLong(1),r.getString(2)),RunJournal.hash(raw));
            if(!rows.isEmpty())return rows.get(0);
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"平台 API Key 无效或已删除");
    }
    static ResponseStatusException forbidden(){return new ResponseStatusException(HttpStatus.FORBIDDEN,"没有权限");}
    static ResponseStatusException missing(){return new ResponseStatusException(HttpStatus.NOT_FOUND,"记录不存在");}
}
