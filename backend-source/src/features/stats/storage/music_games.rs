use super::StatsStorage;
use crate::AppError;
use sqlx::Row;
fn error(e: impl std::fmt::Display) -> AppError {
    AppError::Internal(format!("小游戏榜单: {e}"))
}
impl StatsStorage {
    pub async fn record_music_game_win(
        &self,
        id: &str,
        kind: &str,
        mode: &str,
        user: &str,
        count: usize,
        elapsed: i64,
    ) -> Result<(), AppError> {
        sqlx::query("INSERT INTO music_game_wins(game_id,kind,mode,user_hash,song_count,elapsed_ms,finished_at) VALUES(?,?,?,?,?,?,?) ON CONFLICT(game_id) DO NOTHING")
            .bind(id).bind(kind).bind(mode).bind(user).bind(count as i64).bind(elapsed).bind(chrono::Utc::now().to_rfc3339()).execute(&self.pool).await.map_err(error)?;
        Ok(())
    }
    pub async fn music_game_leaderboard(
        &self,
        user: &str,
        kind: &str,
        board: &str,
        count: usize,
    ) -> Result<serde_json::Value, AppError> {
        if !matches!(kind, "letter" | "guess")
            || !matches!(board, "wins" | "time")
            || (board == "time" && kind != "letter")
            || !(1..=20).contains(&count)
        {
            return Err(AppError::Validation("榜单类型或选曲数量无效".into()));
        }
        let timed = board == "time";
        let filter = if timed {
            "AND w.mode='single' AND w.song_count=?"
        } else {
            ""
        };
        let aggregate = if timed {
            "MIN(w.elapsed_ms)"
        } else {
            "COUNT(*)"
        };
        let order = if timed { "ASC" } else { "DESC" };
        let sql = format!(
            "SELECT w.user_hash,{aggregate} value, CASE WHEN p.is_public=1 THEN COALESCE(NULLIF(p.nickname,''),NULLIF(p.alias,''),'Phigros Player') ELSE '匿名玩家' END nickname,COALESCE(p.is_public=1 AND p.is_sponsor=1 AND p.show_gold_nickname=1,0) AS sponsor_highlight FROM music_game_wins w LEFT JOIN user_profile p ON p.user_hash=w.user_hash LEFT JOIN leaderboard_rks l ON l.user_hash=w.user_hash WHERE w.kind=? {filter} AND COALESCE(l.is_hidden,0)=0 AND NOT EXISTS(SELECT 1 FROM publicly_restricted_users b WHERE b.user_hash=w.user_hash) GROUP BY w.user_hash ORDER BY value {order},w.user_hash ASC LIMIT 100"
        );
        let mut query = sqlx::query(&sql).bind(kind);
        if timed {
            query = query.bind(count as i64);
        }
        let rows = query.fetch_all(&self.pool).await.map_err(error)?;
        let mine = format!(
            "SELECT {aggregate} FROM music_game_wins w WHERE w.kind=? {filter} AND w.user_hash=?"
        );
        let mut query = sqlx::query_scalar::<_, Option<i64>>(&mine).bind(kind);
        if timed {
            query = query.bind(count as i64);
        }
        let my_value = query
            .bind(user)
            .fetch_one(&self.pool)
            .await
            .map_err(error)?;
        let items:Vec<_>=rows.iter().enumerate().map(|(i,r)|serde_json::json!({"rank":i+1,"nickname":r.get::<String,_>("nickname"),"value":r.get::<i64,_>("value"),"sponsorHighlight":r.get::<bool,_>("sponsor_highlight"),"isMe":r.get::<String,_>("user_hash")==user})).collect();
        Ok(
            serde_json::json!({"kind":kind,"board":board,"songCount":count,"items":items,"myValue":my_value}),
        )
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[tokio::test]
    async fn wins_and_times_are_durable_private_idempotent_and_count_scoped() {
        let path = std::env::temp_dir().join(format!("music-board-{}.db", uuid::Uuid::new_v4()));
        let db = StatsStorage::connect_sqlite(path.to_str().unwrap(), false)
            .await
            .unwrap();
        db.init_schema().await.unwrap();
        for (id, user, count, time) in [
            ("a1", "a", 10, 8000),
            ("a2", "a", 5, 1000),
            ("b1", "b", 10, 6000),
        ] {
            db.record_music_game_win(id, "letter", "single", user, count, time)
                .await
                .unwrap();
        }
        db.record_music_game_win("a1", "letter", "single", "a", 10, 1)
            .await
            .unwrap();
        assert_eq!(
            db.music_game_leaderboard("a", "letter", "wins", 10)
                .await
                .unwrap()["myValue"],
            2
        );
        db.pool.close().await;
        let db = StatsStorage::connect_sqlite(path.to_str().unwrap(), false)
            .await
            .unwrap();
        sqlx::query("INSERT INTO user_profile(user_hash,nickname,is_public,created_at,updated_at) VALUES('a','公开玩家',1,'',''),('b','不应公开的姓名',0,'','')").execute(&db.pool).await.unwrap();
        let times = db
            .music_game_leaderboard("a", "letter", "time", 10)
            .await
            .unwrap();
        assert_eq!(times["items"][0]["value"], 6000);
        assert_eq!(times["myValue"], 8000);
        assert_eq!(times["items"][0]["nickname"], "匿名玩家");
        assert!(!times.to_string().contains("user_hash"));
        assert!(!times.to_string().contains("不应公开的姓名"));
        assert_eq!(times["items"][1]["nickname"], "公开玩家");
        sqlx::query("INSERT INTO user_access_restrictions(user_hash,restriction_type,updated_by,updated_at) VALUES('b','public_hidden','test','2026-10-31T00:00:00Z')")
            .execute(&db.pool)
            .await
            .unwrap();
        assert_eq!(
            db.music_game_leaderboard("a", "letter", "time", 10)
                .await
                .unwrap()["items"]
                .as_array()
                .unwrap()
                .len(),
            1
        );
        assert!(
            db.music_game_leaderboard("a", "guess", "time", 10)
                .await
                .is_err()
        );
        db.pool.close().await;
        let _ = std::fs::remove_file(path);
    }
}
