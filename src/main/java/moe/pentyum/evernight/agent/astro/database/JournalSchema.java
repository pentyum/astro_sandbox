package moe.pentyum.evernight.agent.astro.database;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.stereotype.Component;

@Component
final class JournalSchema {
    private static final int CURRENT=7;
    JournalSchema(JdbcTemplate database,org.springframework.core.env.Environment env) {
        if(!env.getProperty("ASTRO_MIGRATE",Boolean.class,true)){
            if(!Integer.valueOf(CURRENT).equals(database.queryForObject(
                    "SELECT MAX(version) FROM observatory_journal_schema",Integer.class)))
                throw new IllegalStateException("请先升级观测台数据库到版本 "+CURRENT);
            return;
        }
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
                if(db.queryForObject("SELECT COUNT(*) FROM observatory_journal_schema WHERE version=1",Integer.class)==0){
                    baseTables(db);
                    db.update("INSERT INTO observatory_journal_schema(version) VALUES(1)");
                }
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
                if(db.queryForObject("SELECT COUNT(*) FROM observatory_journal_schema WHERE version=6",Integer.class)==0){
                    upgradeV6(db);
                    db.update("INSERT INTO observatory_journal_schema(version) VALUES(6)");
                }
                if(db.queryForObject("SELECT COUNT(*) FROM observatory_journal_schema WHERE version=7",Integer.class)==0){
                    db.execute("""
                        CREATE TABLE IF NOT EXISTS observatory_image (
                            run_id CHAR(36) CHARACTER SET ascii NOT NULL, step_no INT NOT NULL, part INT NOT NULL,
                            data MEDIUMBLOB NOT NULL, PRIMARY KEY(run_id,step_no,part),
                            FOREIGN KEY(run_id,step_no) REFERENCES observatory_step(run_id,step_no) ON DELETE CASCADE
                        ) ENGINE=InnoDB""");
                    db.update("INSERT INTO observatory_journal_schema(version) VALUES(7)");
                }
            }
            finally { db.queryForObject("SELECT RELEASE_LOCK(?)", Integer.class, lock); }
            return null;
        });
    }

    private static void baseTables(JdbcTemplate db){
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
        db.execute("CREATE TABLE IF NOT EXISTS observatory_world (owner_hash BINARY(32) PRIMARY KEY, settings JSON NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP) ENGINE=InnoDB");
        db.execute("CREATE TABLE IF NOT EXISTS observatory_player_grant (grant_hash BINARY(32) PRIMARY KEY, owner_hash BINARY(32) NOT NULL, FOREIGN KEY(owner_hash) REFERENCES observatory_world(owner_hash) ON DELETE CASCADE) ENGINE=InnoDB");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_game (
                id CHAR(36) CHARACTER SET ascii PRIMARY KEY,owner_hash BINARY(32) NOT NULL UNIQUE,
                creator_id BIGINT NULL,listed BOOLEAN NOT NULL,closed_at TIMESTAMP(6) NULL,
                FOREIGN KEY(creator_id) REFERENCES observatory_account(id),
                FOREIGN KEY(owner_hash) REFERENCES observatory_world(owner_hash)) ENGINE=InnoDB""");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_pvp (
              game_id CHAR(36) CHARACTER SET ascii PRIMARY KEY, stage VARCHAR(12) NOT NULL,
              state JSON NOT NULL, due_at BIGINT NOT NULL, INDEX due_rooms(stage,due_at)) ENGINE=InnoDB""");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_pvp_log (
              id BIGINT PRIMARY KEY AUTO_INCREMENT, game_id CHAR(36) CHARACTER SET ascii NOT NULL,
              sender CHAR(36) CHARACTER SET ascii, recipient CHAR(36) CHARACTER SET ascii,
              event JSON NOT NULL, INDEX by_game(game_id,id),
              FOREIGN KEY(game_id) REFERENCES observatory_pvp(game_id) ON DELETE CASCADE) ENGINE=InnoDB""");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_pvp_receipt (
              run_id CHAR(36) CHARACTER SET ascii NOT NULL,retry_key VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
              input_hash BINARY(32) NOT NULL,receipt JSON NOT NULL,source_ip VARCHAR(64) NOT NULL,
              PRIMARY KEY(run_id,retry_key)) ENGINE=InnoDB""");
        db.execute("CREATE TABLE IF NOT EXISTS observatory_population (id BIGINT PRIMARY KEY AUTO_INCREMENT, rules JSON NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP) ENGINE=InnoDB");
        db.execute("CREATE TABLE IF NOT EXISTS observatory_system (generation BIGINT NOT NULL, host_key VARCHAR(40) NOT NULL, solar BOOLEAN, real_planets INT, real_moons INT, planets INT, moons INT, model JSON NOT NULL, PRIMARY KEY(generation,host_key)) ENGINE=InnoDB");
        db.execute("CREATE TABLE IF NOT EXISTS observatory_active (id TINYINT PRIMARY KEY, generation BIGINT NULL) ENGINE=InnoDB");
        db.update("INSERT IGNORE INTO observatory_active VALUES (1,NULL)");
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

    // Backfill from the event log, even when retrying partially completed DDL.
    private static void upgradeV6(JdbcTemplate db){
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_publication(
                run_id CHAR(36) CHARACTER SET ascii PRIMARY KEY,
                task_id CHAR(36) CHARACTER SET ascii NOT NULL UNIQUE,
                published_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
            ) ENGINE=InnoDB""");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_totals (
                run_id CHAR(36) CHARACTER SET ascii PRIMARY KEY,
                seconds_total DECIMAL(40,3) NOT NULL, latest DOUBLE, spent DECIMAL(54,2),
                observations INT NOT NULL, last_observation INT,
                FOREIGN KEY(run_id) REFERENCES observatory_run(id) ON DELETE CASCADE
            ) ENGINE=InnoDB""");
        db.execute("""
            CREATE TABLE IF NOT EXISTS observatory_round (
                run_id CHAR(36) CHARACTER SET ascii NOT NULL, round_no INT NOT NULL, step_no INT NOT NULL,
                PRIMARY KEY(run_id,round_no), UNIQUE KEY source_step(run_id,step_no),
                FOREIGN KEY(run_id,step_no) REFERENCES observatory_step(run_id,step_no) ON DELETE CASCADE
            ) ENGINE=InnoDB""");
        // Forward-only runs start at t=0, so their maximum accepted shutter start is their elapsed time.
        db.execute("""
            CREATE OR REPLACE SQL SECURITY INVOKER VIEW observatory_metric_check AS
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
        db.update("""
            REPLACE INTO observatory_round(run_id,round_no,step_no)
            SELECT run_id,ROW_NUMBER() OVER(PARTITION BY run_id ORDER BY step_no),step_no
            FROM observatory_step WHERE kind='observation'""");
        db.update("""
            REPLACE INTO observatory_totals(run_id,seconds_total,latest,spent,observations,last_observation)
            SELECT m.run_id,m.totalExposureSeconds,m.elapsedObservationSeconds,m.totalSpent,
                   COALESCE(r.observations,0),r.last_observation
              FROM observatory_metric_check m
              LEFT JOIN (SELECT run_id,MAX(round_no) observations, MAX(step_no) last_observation
                         FROM observatory_round GROUP BY run_id) r ON r.run_id=m.run_id""");
        db.execute("""
            CREATE OR REPLACE SQL SECURITY INVOKER VIEW observatory_exposure_metric AS
            SELECT run_id,seconds_total AS totalExposureSeconds, latest AS elapsedObservationSeconds,
                   spent AS totalSpent FROM observatory_totals""");
    }
}
