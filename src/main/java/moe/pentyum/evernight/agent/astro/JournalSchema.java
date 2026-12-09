package moe.pentyum.evernight.agent.astro;

import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.stereotype.Component;

@Component
@DependsOn({"accounts","worldStore"})
final class JournalSchema {
    JournalSchema(JdbcTemplate database) {
        database.execute((ConnectionCallback<Void>) connection -> {
            var db = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            String lock = db.queryForObject("SELECT CONCAT('astro-schema-',LEFT(SHA2(DATABASE(),256),48))", String.class);
            if (!Integer.valueOf(1).equals(db.queryForObject("SELECT GET_LOCK(?,60)", Integer.class, lock)))
                throw new IllegalStateException("等待观测记录数据库升级超时");
            try {
                db.execute("""
                    CREATE TABLE IF NOT EXISTS observatory_journal_schema (
                        version INT PRIMARY KEY, applied_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                    ) ENGINE=InnoDB""");
                if(db.queryForObject("SELECT COUNT(*) FROM observatory_journal_schema WHERE version=2",Integer.class)==0){
                    migrate(db);
                    db.update("INSERT INTO observatory_journal_schema(version) VALUES(2)");
                }
                if(db.queryForObject("SELECT COUNT(*) FROM observatory_journal_schema WHERE version=3",Integer.class)==0){
                    db.execute("""
                        CREATE TABLE IF NOT EXISTS observatory_match_video (
                        run_id CHAR(36) CHARACTER SET ascii PRIMARY KEY, state VARCHAR(16) NOT NULL,
                        bytes BIGINT NOT NULL DEFAULT 0,error_text VARCHAR(300) NOT NULL DEFAULT '',
                        queued_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),render_settings JSON,billing_user BIGINT NOT NULL,
                        task_id CHAR(36) CHARACTER SET ascii UNIQUE,FOREIGN KEY(run_id) REFERENCES observatory_pvp(game_id)) ENGINE=InnoDB""");
                    db.execute("""
                        CREATE OR REPLACE VIEW observatory_video_queue AS
                        SELECT run_id,state,bytes,error_text,queued_at,render_settings,billing_user,task_id,0 AS match_video FROM observatory_video
                        UNION ALL SELECT run_id,state,bytes,error_text,queued_at,render_settings,billing_user,task_id,1 FROM observatory_match_video""");
                    db.update("INSERT INTO observatory_journal_schema(version) VALUES(3)");
                }
                if(db.queryForObject("SELECT COUNT(*) FROM observatory_journal_schema WHERE version=4",Integer.class)==0){
                    // Older classic rooms never stored their creator. A participant need not be the host.
                    if(db.queryForObject("""
                        SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()
                        AND table_name='observatory_game' AND column_name='close_hash'""",Integer.class)>0){
                        db.execute("""
                            ALTER TABLE observatory_game ADD COLUMN creator_id BIGINT NULL,
                            ADD FOREIGN KEY(creator_id) REFERENCES observatory_account(id), DROP COLUMN close_hash""");
                    }
                    db.update("""
                        UPDATE observatory_game g JOIN observatory_pvp p ON p.game_id=g.id
                        JOIN observatory_account a ON a.id=JSON_VALUE(p.state,'$.creator' RETURNING UNSIGNED)
                        SET g.creator_id=a.id WHERE g.creator_id IS NULL""");
                    db.update("INSERT INTO observatory_journal_schema(version) VALUES(4)");
                }
                if(db.queryForObject("SELECT COUNT(*) FROM observatory_journal_schema WHERE version=5",Integer.class)==0){
                    // Discard the old PvP copy only after its recorded account has been preserved.
                    if(db.queryForObject("""
                        SELECT EXISTS(SELECT 1 FROM observatory_pvp p LEFT JOIN observatory_game g ON g.id=p.game_id
                        WHERE JSON_CONTAINS_PATH(p.state,'one','$.creator') AND (g.creator_id IS NULL OR
                        NOT (g.creator_id <=> JSON_VALUE(p.state,'$.creator' RETURNING UNSIGNED))))""",Boolean.class))
                        throw new IllegalStateException("PvP 建局账号与房间归属不一致，已保留原状态");
                    db.update("""
                        UPDATE observatory_pvp SET state=JSON_REMOVE(state,'$.creator')
                        WHERE JSON_CONTAINS_PATH(state,'one','$.creator')""");
                    db.update("INSERT INTO observatory_journal_schema(version) VALUES(5)");
                }
            }
            finally { db.queryForObject("SELECT RELEASE_LOCK(?)", Integer.class, lock); }
            return null;
        });
    }

    private static void migrate(JdbcTemplate db) {
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_run (
            id CHAR(36) CHARACTER SET ascii PRIMARY KEY, owner_hash BINARY(32) NOT NULL,
            agent_name VARCHAR(100) NOT NULL, step_count INT NOT NULL DEFAULT 0, finished BOOLEAN NOT NULL DEFAULT FALSE,
            archived BOOLEAN NOT NULL DEFAULT FALSE, created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
            updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
            INDEX by_world(owner_hash,created_at), FOREIGN KEY(owner_hash) REFERENCES observatory_world(owner_hash)) ENGINE=InnoDB""");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_run_account (
            run_id CHAR(36) CHARACTER SET ascii PRIMARY KEY,user_id BIGINT NOT NULL,key_id CHAR(36) CHARACTER SET ascii,
            FOREIGN KEY(run_id) REFERENCES observatory_run(id) ON DELETE CASCADE,
            FOREIGN KEY(user_id) REFERENCES observatory_account(id),FOREIGN KEY(key_id) REFERENCES observatory_api_key(id) ON DELETE SET NULL,
            INDEX by_user(user_id,run_id)) ENGINE=InnoDB""");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_run_identity (
            run_id CHAR(36) CHARACTER SET ascii PRIMARY KEY, harness VARCHAR(160) NOT NULL, model VARCHAR(160) NOT NULL,
            registration_ip VARCHAR(64) CHARACTER SET ascii,
            FOREIGN KEY(run_id) REFERENCES observatory_run(id)) ENGINE=InnoDB""");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_step (
            run_id CHAR(36) CHARACTER SET ascii NOT NULL, step_no INT NOT NULL, kind VARCHAR(16) NOT NULL,
            retry_key VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin, input_hash BINARY(32),
            event JSON NOT NULL, response MEDIUMBLOB NOT NULL, sky MEDIUMBLOB, PRIMARY KEY(run_id,step_no),
            UNIQUE KEY retry(run_id,retry_key), INDEX obs(run_id,kind,step_no),
            FOREIGN KEY(run_id) REFERENCES observatory_run(id)) ENGINE=InnoDB""");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_business (
            run_id CHAR(36) CHARACTER SET ascii PRIMARY KEY, state JSON NOT NULL,
            FOREIGN KEY(run_id) REFERENCES observatory_run(id) ON DELETE CASCADE) ENGINE=InnoDB""");
        // Forward-only runs start at t=0, so their maximum accepted shutter start is their elapsed time.
        db.execute("""
            CREATE OR REPLACE SQL SECURITY INVOKER VIEW observatory_exposure_metric AS
            SELECT r.id AS run_id,COALESCE(m.exposure,0) AS totalExposureSeconds,
                   CASE WHEN w.settings->>'$.stationRule.timeForwardOnly'='true' THEN COALESCE(m.latest,0) END AS elapsedObservationSeconds,
                   CASE WHEN JSON_TYPE(w.settings->'$.stationRule.management')='OBJECT' THEN COALESCE(m.spent,0) END AS totalSpent
            FROM observatory_run r JOIN observatory_world w ON w.owner_hash=r.owner_hash
            LEFT JOIN LATERAL (
                SELECT SUM(JSON_VALUE(event,'$.exposureSeconds' RETURNING DECIMAL(18,3))) AS exposure,
                       MAX(CASE WHEN kind='observation' THEN JSON_VALUE(event,'$.t' RETURNING DOUBLE) END) AS latest,
                       SUM(JSON_VALUE(event,'$.charge.cost' RETURNING DECIMAL(32,2))) AS spent
                FROM observatory_step FORCE INDEX (PRIMARY) WHERE run_id=r.id AND kind IN ('observation','build_site','equip')
            ) m ON TRUE""");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_registration (
            key_id CHAR(36) CHARACTER SET ascii NOT NULL,retry_key VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
            input_hash BINARY(32) NOT NULL,run_id CHAR(36) CHARACTER SET ascii NOT NULL,
            PRIMARY KEY(key_id,retry_key), FOREIGN KEY(run_id) REFERENCES observatory_run(id) ON DELETE CASCADE
            ) ENGINE=InnoDB""");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_video (
            run_id CHAR(36) CHARACTER SET ascii PRIMARY KEY, state VARCHAR(16) NOT NULL,
            bytes BIGINT NOT NULL DEFAULT 0,error_text VARCHAR(300) NOT NULL DEFAULT '',
            queued_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), render_settings JSON,billing_user BIGINT NOT NULL DEFAULT 1,
            task_id CHAR(36) CHARACTER SET ascii UNIQUE, FOREIGN KEY(run_id) REFERENCES observatory_run(id)) ENGINE=InnoDB""");
    }
}
