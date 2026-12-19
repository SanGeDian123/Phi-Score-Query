use std::{path::Path, time::Duration};

use sqlx::{ConnectOptions, Row, SqlitePool, sqlite::SqliteConnectOptions};

use crate::error::AppError;

use super::StatsStorage;

impl StatsStorage {
    pub async fn connect_sqlite(path: &str, wal: bool) -> Result<Self, AppError> {
        // 关键：通过 `SqliteConnectOptions` 的 pragma/factories 设置，确保池中每条连接
        // （含后台归档/清理、summary 读连接）都生效，避免旧实现里手动 PRAGMA
        // 只作用于首条连接而导致其它连接仍走默认 synchronous=FULL 的开销。
        let mut opt = SqliteConnectOptions::new()
            .filename(Path::new(path))
            .create_if_missing(true)
            .busy_timeout(Duration::from_secs(5))
            .foreign_keys(true)
            .synchronous(sqlx::sqlite::SqliteSynchronous::Normal)
            .log_statements(tracing::log::LevelFilter::Off);
        if wal {
            opt = opt.journal_mode(sqlx::sqlite::SqliteJournalMode::Wal);
        }
        let pool = SqlitePool::connect_with(opt)
            .await
            .map_err(|e| AppError::Internal(format!("sqlite connect: {e}")))?;
        Ok(Self { pool })
    }

    pub async fn init_schema(&self) -> Result<(), AppError> {
        crate::features::chart_tags::init(&self.pool).await?;
        crate::features::feedback::init(&self.pool).await?;
        let ddl = r"
        CREATE TABLE IF NOT EXISTS events (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            ts_utc TEXT NOT NULL,
            route TEXT,
            feature TEXT,
            action TEXT,
            method TEXT,
            status INTEGER,
            duration_ms INTEGER,
            user_hash TEXT,
            client_ip_hash TEXT,
            instance TEXT,
            extra_json TEXT
        );
        -- 精简索引：从 13 个降至 4 个核心索引，提升写入性能
        -- 时间范围查询（预聚合/归档/热数据回退）
        CREATE INDEX IF NOT EXISTS idx_events_ts ON events(ts_utc);
        -- 按天聚合（每日预聚合任务）
        CREATE INDEX IF NOT EXISTS idx_events_day ON events(substr(ts_utc,1,10));
        -- 按功能+时间聚合（feature/route 查询）
        CREATE INDEX IF NOT EXISTS idx_events_ts_agg ON events(ts_utc, route, method, status)
            WHERE route IS NOT NULL;
        -- 按用户+时间（用户去重计数）
        CREATE INDEX IF NOT EXISTS idx_events_ts_user ON events(ts_utc, user_hash)
            WHERE user_hash IS NOT NULL;

        -- 按状态码聚合（http 请求维度），用于 summary status_codes 快速路径
        CREATE TABLE IF NOT EXISTS daily_status (
            date TEXT NOT NULL,
            status INTEGER NOT NULL,
            count INTEGER NOT NULL,
            PRIMARY KEY(date, status)
        );
        -- 按 instance 聚合（全量事件带 instance 的行），用于 summary instances 快速路径
        CREATE TABLE IF NOT EXISTS daily_instance (
            date TEXT NOT NULL,
            instance TEXT NOT NULL,
            count INTEGER NOT NULL,
            last_ts TEXT,
            PRIMARY KEY(date, instance)
        );
        -- 按 feature+action 聚合（业务打点维度），用于 summary actions 快速路径
        CREATE TABLE IF NOT EXISTS daily_action (
            date TEXT NOT NULL,
            feature TEXT NOT NULL,
            action TEXT NOT NULL,
            count INTEGER NOT NULL,
            last_ts TEXT,
            PRIMARY KEY(date, feature, action)
        );
        -- 按 user_hash+kind 聚合（每日去重），用于 summary unique_users / by_kind 快速路径
        CREATE TABLE IF NOT EXISTS daily_user (
            date TEXT NOT NULL,
            user_hash TEXT NOT NULL,
            kind TEXT,
            PRIMARY KEY(date, user_hash, kind)
        );
        -- 按 client_ip_hash 聚合（每日去重，仅 route NOT NULL 的 http 行），用于 summary unique_ips 快速路径
        CREATE TABLE IF NOT EXISTS daily_ip (
            date TEXT NOT NULL,
            ip_hash TEXT NOT NULL,
            PRIMARY KEY(date, ip_hash)
        );

        CREATE TABLE IF NOT EXISTS daily_agg (
            date TEXT NOT NULL,
            feature TEXT,
            route TEXT,
            method TEXT,
            count INTEGER NOT NULL,
            err_count INTEGER NOT NULL,
            PRIMARY KEY(date, feature, route, method)
        );

        -- DAU 预聚合表（每日批量写入，读时毫秒级）
        CREATE TABLE IF NOT EXISTS daily_dau (
            date TEXT PRIMARY KEY,
            active_users INTEGER NOT NULL DEFAULT 0,
            active_ips INTEGER NOT NULL DEFAULT 0
        );

        -- 延迟统计预聚合表
        CREATE TABLE IF NOT EXISTS daily_latency (
            date TEXT NOT NULL,
            feature TEXT,
            route TEXT,
            method TEXT,
            sample_count INTEGER NOT NULL,
            min_ms INTEGER,
            avg_ms REAL,
            max_ms INTEGER,
            PRIMARY KEY(date, feature, route, method)
        );
        -- 记录已聚合的 UTC 日（用于 summary 快速路径检测 daily_agg 是否覆盖某段范围）
        CREATE INDEX IF NOT EXISTS idx_daily_agg_date ON daily_agg(date);
        -- summary 快速路径只会在「预聚合已补齐」的前提下开启，避免误取部分天 preagg 返回缺失
        CREATE TABLE IF NOT EXISTS stats_meta (
            key TEXT PRIMARY KEY,
            value TEXT
        );

        CREATE TABLE IF NOT EXISTS bp_rooms (
            code TEXT PRIMARY KEY, host TEXT NOT NULL, request_id TEXT NOT NULL, members TEXT NOT NULL,
            password_salt BLOB NOT NULL, password_hash BLOB NOT NULL,
            starts INTEGER NOT NULL, ends INTEGER NOT NULL,
            charts TEXT NOT NULL, progress TEXT NOT NULL, revision INTEGER NOT NULL DEFAULT 0,
            UNIQUE(host, request_id)
        );
        CREATE INDEX IF NOT EXISTS bp_rooms_expiry ON bp_rooms(ends);

        CREATE TABLE IF NOT EXISTS app_sponsors (
            id INTEGER PRIMARY KEY CHECK (id = 1),
            revision INTEGER NOT NULL,
            names_json TEXT NOT NULL
        );
        INSERT OR IGNORE INTO app_sponsors (id, revision, names_json) VALUES (1, 0, '[]');

        -- Leaderboard tables (no images, textual details only)
        CREATE TABLE IF NOT EXISTS leaderboard_rks (
            user_hash TEXT PRIMARY KEY,
            total_rks REAL NOT NULL,
            user_kind TEXT,
            suspicion_score REAL NOT NULL DEFAULT 0.0,
            is_hidden INTEGER NOT NULL DEFAULT 0,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_lb_rks_order ON leaderboard_rks(total_rks DESC, updated_at ASC, user_hash ASC);
        CREATE INDEX IF NOT EXISTS idx_lb_visible_order ON leaderboard_rks(is_hidden, total_rks DESC, updated_at ASC, user_hash ASC);
        CREATE INDEX IF NOT EXISTS idx_lb_suspicion_order ON leaderboard_rks(suspicion_score DESC, total_rks DESC, user_hash ASC);

        CREATE TABLE IF NOT EXISTS user_profile (
            user_hash TEXT PRIMARY KEY,
            alias TEXT UNIQUE COLLATE NOCASE,
            nickname TEXT,
            avatar TEXT,
            challenge_mode_rank INTEGER,
            is_public INTEGER NOT NULL DEFAULT 0,
            show_rks_composition INTEGER NOT NULL DEFAULT 1,
            show_best_top3 INTEGER NOT NULL DEFAULT 1,
            show_ap_top3 INTEGER NOT NULL DEFAULT 1,
            is_sponsor INTEGER NOT NULL DEFAULT 0,
            show_gold_nickname INTEGER NOT NULL DEFAULT 1,
            user_kind TEXT,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_profile_public ON user_profile(is_public);

        CREATE TABLE IF NOT EXISTS save_submissions (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            user_hash TEXT NOT NULL,
            total_rks REAL NOT NULL,
            acc_stats TEXT,
            rks_jump REAL,
            route TEXT,
            client_ip_hash TEXT,
            details_json TEXT,
            suspicion_score REAL NOT NULL DEFAULT 0.0,
            created_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_submissions_user ON save_submissions(user_hash, created_at DESC);
        CREATE INDEX IF NOT EXISTS idx_submissions_user_created_id ON save_submissions(user_hash, created_at DESC, id DESC);
        CREATE INDEX IF NOT EXISTS idx_submissions_user_total_rks ON save_submissions(user_hash, total_rks DESC);

        -- 每个账号每张谱面的最新有效成绩，用于公开的评级达成率聚合。
        CREATE TABLE IF NOT EXISTS chart_achievement_samples (
            user_hash TEXT NOT NULL,
            song_id TEXT NOT NULL,
            difficulty TEXT NOT NULL,
            score INTEGER NOT NULL,
            is_full_combo INTEGER NOT NULL DEFAULT 0,
            acc REAL,
            updated_at TEXT NOT NULL,
            PRIMARY KEY(user_hash, song_id, difficulty)
        );
        CREATE INDEX IF NOT EXISTS idx_chart_achievement_lookup
            ON chart_achievement_samples(song_id, difficulty);

        -- RKS 猜猜乐匿名题库。只保存脱敏后的 B30 线索和两位小数总 RKS，
        -- 不保存原始存档、SessionToken、头像或昵称。
        CREATE TABLE IF NOT EXISTS daily_checkins (
            user_hash TEXT NOT NULL, date TEXT NOT NULL,
            coin INTEGER NOT NULL CHECK(coin BETWEEN 15 AND 50),
            luck INTEGER NOT NULL CHECK(luck BETWEEN 0 AND 100),
            record_json TEXT NOT NULL, PRIMARY KEY(user_hash,date)
        );
        CREATE INDEX IF NOT EXISTS idx_checkins_date ON daily_checkins(date);
        CREATE TABLE IF NOT EXISTS rks_guess_snapshots (
            user_hash TEXT PRIMARY KEY,
            total_rks REAL NOT NULL,
            clues_json TEXT NOT NULL,
            updated_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_rks_guess_snapshot_updated
            ON rks_guess_snapshots(updated_at DESC);

        CREATE TABLE IF NOT EXISTS music_game_wins (
            game_id TEXT PRIMARY KEY, kind TEXT NOT NULL CHECK(kind IN ('letter','guess')),
            mode TEXT NOT NULL CHECK(mode IN ('single','public','room')), user_hash TEXT NOT NULL,
            song_count INTEGER NOT NULL CHECK(song_count BETWEEN 1 AND 20), elapsed_ms INTEGER NOT NULL CHECK(elapsed_ms>=0),
            finished_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_music_game_wins ON music_game_wins(kind,user_hash,song_count);
        CREATE TABLE IF NOT EXISTS rks_guess_wins (
            game_id TEXT PRIMARY KEY,
            user_hash TEXT NOT NULL,
            mode TEXT NOT NULL CHECK(mode IN ('single','public')),
            finished_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_rks_guess_wins_user ON rks_guess_wins(user_hash,finished_at);

        CREATE TABLE IF NOT EXISTS leaderboard_details (
            user_hash TEXT PRIMARY KEY,
            rks_composition_json TEXT,
            best_top3_json TEXT,
            ap_top3_json TEXT,
            updated_at TEXT NOT NULL
        );

        CREATE TABLE IF NOT EXISTS session_token_blacklist (
            jti TEXT PRIMARY KEY,
            expires_at TEXT NOT NULL,
            created_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_session_blacklist_expires_at ON session_token_blacklist(expires_at);

        CREATE TABLE IF NOT EXISTS session_logout_gate (
            user_hash TEXT PRIMARY KEY,
            logout_before TEXT NOT NULL,
            expires_at TEXT NOT NULL,
            updated_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_session_logout_gate_expires_at ON session_logout_gate(expires_at);

        CREATE TABLE IF NOT EXISTS user_moderation_state (
            user_hash TEXT PRIMARY KEY,
            status TEXT NOT NULL DEFAULT 'active',
            reason TEXT,
            updated_by TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            expires_at TEXT
        );
        CREATE INDEX IF NOT EXISTS idx_user_moderation_status ON user_moderation_state(status, updated_at DESC);
        CREATE INDEX IF NOT EXISTS idx_user_moderation_status_nocase ON user_moderation_state(status COLLATE NOCASE, updated_at DESC);

        CREATE TABLE IF NOT EXISTS moderation_flags (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            user_hash TEXT NOT NULL,
            status TEXT NOT NULL,
            reason TEXT,
            severity INTEGER NOT NULL DEFAULT 0,
            created_by TEXT NOT NULL,
            created_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_moderation_flags_user_created ON moderation_flags(user_hash, created_at DESC);

        CREATE TABLE IF NOT EXISTS user_access_restrictions (
            user_hash TEXT NOT NULL,
            restriction_type TEXT NOT NULL,
            reason TEXT,
            updated_by TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            expires_at TEXT,
            revoked_at TEXT,
            PRIMARY KEY(user_hash, restriction_type)
        );
        CREATE INDEX IF NOT EXISTS idx_user_access_restrictions_active
            ON user_access_restrictions(restriction_type, expires_at, revoked_at);

        CREATE VIEW IF NOT EXISTS publicly_restricted_users AS
            SELECT user_hash FROM user_access_restrictions
            WHERE restriction_type IN ('public_hidden', 'account_suspended')
              AND revoked_at IS NULL
              AND (expires_at IS NULL OR julianday(expires_at)>julianday('now'))
            UNION
            SELECT user_hash FROM user_moderation_state WHERE status='banned' COLLATE NOCASE;

        CREATE TABLE IF NOT EXISTS moderation_appeals (
            id TEXT PRIMARY KEY,
            user_hash TEXT NOT NULL,
            restriction_type TEXT NOT NULL,
            body TEXT NOT NULL,
            status TEXT NOT NULL DEFAULT 'pending',
            admin_reply TEXT NOT NULL DEFAULT '',
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_moderation_appeals_status_date
            ON moderation_appeals(status, created_at DESC);
        CREATE INDEX IF NOT EXISTS idx_moderation_appeals_user_date
            ON moderation_appeals(user_hash, created_at DESC);
        CREATE UNIQUE INDEX IF NOT EXISTS idx_moderation_appeals_one_pending
            ON moderation_appeals(user_hash, restriction_type)
            WHERE status IN ('pending', 'reviewing');
        CREATE TABLE IF NOT EXISTS moderation_appeal_images (
            appeal_id TEXT NOT NULL REFERENCES moderation_appeals(id) ON DELETE CASCADE,
            position INTEGER NOT NULL,
            mime TEXT NOT NULL,
            data BLOB NOT NULL,
            PRIMARY KEY(appeal_id, position)
        );

        CREATE TABLE IF NOT EXISTS suggestion_posts (
            id TEXT PRIMARY KEY,
            user_hash TEXT NOT NULL,
            description TEXT NOT NULL,
            image_name TEXT NOT NULL,
            nickname TEXT NOT NULL,
            avatar TEXT,
            challenge_mode_rank INTEGER,
            rks REAL NOT NULL DEFAULT 0.0,
            status TEXT NOT NULL DEFAULT 'active',
            created_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_suggestion_posts_active_created
            ON suggestion_posts(status, created_at DESC);
        CREATE INDEX IF NOT EXISTS idx_suggestion_posts_user_created
            ON suggestion_posts(user_hash, created_at DESC);
        CREATE INDEX IF NOT EXISTS idx_suggestion_posts_image ON suggestion_posts(image_name);

        CREATE TABLE IF NOT EXISTS suggestion_comments (
            id TEXT PRIMARY KEY,
            post_id TEXT NOT NULL,
            user_hash TEXT NOT NULL,
            text TEXT NOT NULL DEFAULT '',
            image_name TEXT,
            nickname TEXT NOT NULL,
            avatar TEXT,
            challenge_mode_rank INTEGER,
            rks REAL NOT NULL DEFAULT 0.0,
            status TEXT NOT NULL DEFAULT 'active',
            created_at TEXT NOT NULL,
            FOREIGN KEY(post_id) REFERENCES suggestion_posts(id) ON DELETE CASCADE
        );
        CREATE INDEX IF NOT EXISTS idx_suggestion_comments_post_created
            ON suggestion_comments(post_id, status, created_at ASC);
        CREATE INDEX IF NOT EXISTS idx_suggestion_comments_user_created
            ON suggestion_comments(user_hash, created_at DESC);
        CREATE INDEX IF NOT EXISTS idx_suggestion_comments_image ON suggestion_comments(image_name)
            WHERE image_name IS NOT NULL;
        ";
        sqlx::query(ddl)
            .execute(&self.pool)
            .await
            .map_err(|e| AppError::Internal(format!("init schema: {e}")))?;
        // `daily_agg` 在 fast-path 中需要按 feature/route/max(ts_utc) 输出 last_ts，
        // 而初始建表不含该列，需幂等补一次。
        self.ensure_daily_agg_last_ts_column().await?;
        self.ensure_user_profile_player_columns().await?;
        sqlx::raw_sql(crate::features::afdian::SCHEMA)
            .execute(&self.pool).await
            .map_err(|e| AppError::Internal(format!("afdian schema: {e}")))?;
        self.ensure_chart_achievement_acc_column().await?;
        self.ensure_checkin_time_columns().await?;
        Ok(())
    }

    async fn ensure_checkin_time_columns(&self) -> Result<(), AppError> {
        let mut tx = self.pool.begin_with("BEGIN IMMEDIATE").await
            .map_err(|e| AppError::Internal(format!("begin checkin migration: {e}")))?;
        let result = async {
            let has_time: bool = sqlx::query_scalar(
                "SELECT EXISTS(SELECT 1 FROM pragma_table_info('daily_checkins') WHERE name='checked_in_at')",
            ).fetch_one(&mut *tx).await?;
            if !has_time {
                sqlx::query("ALTER TABLE daily_checkins ADD COLUMN checked_in_at INTEGER")
                    .execute(&mut *tx).await?;
                sqlx::query("ALTER TABLE daily_checkins ADD COLUMN daily_order INTEGER")
                    .execute(&mut *tx).await?;
            }
            sqlx::query("CREATE UNIQUE INDEX IF NOT EXISTS idx_checkins_date_order ON daily_checkins(date, daily_order)")
                .execute(&mut *tx).await?;
            tx.commit().await
        }.await;
        result.map_err(|e| AppError::Internal(format!("checkin migration: {e}")))
    }

    async fn ensure_chart_achievement_acc_column(&self) -> Result<(), AppError> {
        let mut tx = self.pool.begin_with("BEGIN IMMEDIATE").await
            .map_err(|e| AppError::Internal(format!("begin chart achievement migration: {e}")))?;
        let has_acc = sqlx::query_scalar::<_, bool>(
            "SELECT EXISTS(SELECT 1 FROM pragma_table_info('chart_achievement_samples') WHERE name='acc')",
        )
        .fetch_one(&mut *tx)
        .await
        .map_err(|e| AppError::Internal(format!("table_info chart_achievement_samples: {e}")))?;
        if !has_acc {
            sqlx::query("ALTER TABLE chart_achievement_samples ADD COLUMN acc REAL")
                .execute(&mut *tx)
                .await
                .map_err(|e| AppError::Internal(format!("alter chart_achievement_samples acc: {e}")))?;
        }
        tx.commit().await
            .map_err(|e| AppError::Internal(format!("commit chart achievement migration: {e}")))
    }

    /// 读取 stats_meta 键值。不带缺失 key 返回 None。
    pub async fn get_stats_meta(&self, key: &str) -> Result<Option<String>, AppError> {
        let row = sqlx::query("SELECT value FROM stats_meta WHERE key = ?")
            .bind(key)
            .fetch_optional(&self.pool)
            .await
            .map_err(|e| AppError::Internal(format!("read stats_meta {key}: {e}")))?;
        match row {
            Some(r) => r
                .try_get::<String, _>("value")
                .map(Some)
                .map_err(|e| AppError::Internal(format!("decode stats_meta {key}: {e}"))),
            None => Ok(None),
        }
    }

    /// 写入 stats_meta 键值。
    pub async fn set_stats_meta(&self, key: &str, value: &str) -> Result<(), AppError> {
        sqlx::query(
            "INSERT INTO stats_meta (key, value) VALUES (?, ?)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
        )
        .bind(key)
        .bind(value)
        .execute(&self.pool)
        .await
        .map_err(|e| AppError::Internal(format!("write stats_meta {key}: {e}")))?;
        Ok(())
    }

    /// 为历史上未包含 `last_ts` 列的 `daily_agg` 表幂等补列；已存在时跳过。
    async fn ensure_daily_agg_last_ts_column(&self) -> Result<(), AppError> {
        let rows = sqlx::query("PRAGMA table_info(daily_agg)")
            .fetch_all(&self.pool)
            .await
            .map_err(|e| AppError::Internal(format!("table_info daily_agg: {e}")))?;
        let mut has_last_ts = false;
        for r in rows {
            if let Ok(name) = r.try_get::<String, _>("name")
                && name == "last_ts"
            {
                has_last_ts = true;
                break;
            }
        }
        if !has_last_ts {
            sqlx::query("ALTER TABLE daily_agg ADD COLUMN last_ts TEXT")
                .execute(&self.pool)
                .await
                .map_err(|e| AppError::Internal(format!("alter daily_agg last_ts: {e}")))?;
        }
        Ok(())
    }

    /// 为旧排行榜数据库补齐玩家展示资料列；已存在时跳过。
    async fn ensure_user_profile_player_columns(&self) -> Result<(), AppError> {
        let rows = sqlx::query("PRAGMA table_info(user_profile)")
            .fetch_all(&self.pool)
            .await
            .map_err(|e| AppError::Internal(format!("table_info user_profile: {e}")))?;
        let columns: std::collections::HashSet<String> = rows
            .iter()
            .filter_map(|row| row.try_get::<String, _>("name").ok())
            .collect();
        for (name, sql_type) in [
            ("nickname", "TEXT"),
            ("avatar", "TEXT"),
            ("challenge_mode_rank", "INTEGER"),
            ("manual_sponsor", "INTEGER"),
            ("is_sponsor", "INTEGER NOT NULL DEFAULT 0"),
            ("show_gold_nickname", "INTEGER NOT NULL DEFAULT 1"),
        ] {
            if !columns.contains(name) {
                sqlx::query(&format!(
                    "ALTER TABLE user_profile ADD COLUMN {name} {sql_type}"
                ))
                .execute(&self.pool)
                .await
                .map_err(|e| AppError::Internal(format!("alter user_profile {name}: {e}")))?;
            }
        }
        Ok(())
    }
}
