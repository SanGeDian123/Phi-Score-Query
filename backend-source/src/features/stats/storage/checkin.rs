use sqlx::Row;
use super::StatsStorage;
use crate::{AppError, features::checkin::{CheckinRecord, CheckinStatus, CheckinTimeRank}};
fn error(e: impl std::fmt::Display) -> AppError { AppError::Internal(format!("签到存储: {e}")) }
impl StatsStorage {
    pub async fn insert_checkin(&self, user: &str, record: &CheckinRecord, checked_in_at: i64) -> Result<bool, AppError> {
        // The write lock serializes order allocation. Legacy rows count toward the first new order.
        let result = sqlx::query(
            "INSERT INTO daily_checkins(user_hash,date,coin,luck,record_json,checked_in_at,daily_order)
             VALUES(?1,?2,?3,?4,?5,?6,COALESCE(
                 (SELECT daily_order FROM daily_checkins WHERE date=?2 AND daily_order IS NOT NULL ORDER BY daily_order DESC LIMIT 1),
                 (SELECT COUNT(*) FROM daily_checkins WHERE date=?2)
             )+1)
             ON CONFLICT(user_hash,date) DO NOTHING",
        )
        .bind(user).bind(&record.date).bind(record.coin).bind(record.luck)
        .bind(serde_json::to_string(record).map_err(error)?).bind(checked_in_at)
        .execute(&self.pool).await.map_err(error)?;
        Ok(result.rows_affected() == 1)
    }

    pub async fn update_checkin_chart(&self, user: &str, record: &CheckinRecord) -> Result<(), AppError> {
        sqlx::query("UPDATE daily_checkins SET record_json=? WHERE user_hash=? AND date=?")
            .bind(serde_json::to_string(record).map_err(error)?).bind(user).bind(&record.date)
            .execute(&self.pool).await.map_err(error)?;
        Ok(())
    }

    pub async fn checkin_status(&self, user: &str, date: &str, month: &str) -> Result<CheckinStatus, AppError> {
        let mut tx = self.pool.begin().await.map_err(error)?;
        let total = sqlx::query("SELECT COUNT(*) days,COALESCE(SUM(coin),0) coin FROM daily_checkins WHERE user_hash=?").bind(user).fetch_one(&mut *tx).await.map_err(error)?;
        let today: Option<(String, Option<i64>)> = sqlx::query_as("SELECT record_json,daily_order FROM daily_checkins WHERE user_hash=? AND date=?").bind(user).bind(date).fetch_optional(&mut *tx).await.map_err(error)?;
        let dates = sqlx::query_scalar("SELECT date FROM daily_checkins WHERE user_hash=? AND date LIKE ? ORDER BY date").bind(user).bind(format!("{month}-%")).fetch_all(&mut *tx).await.map_err(error)?;
        tx.commit().await.map_err(error)?;
        Ok(CheckinStatus { server_date: date.into(), month: month.into(), total_coin: total.try_get("coin").map_err(error)?, total_days: total.try_get("days").map_err(error)?, daily_order: today.as_ref().and_then(|(_, order)| *order), today: today.map(|(json, _)| serde_json::from_str(&json)).transpose().map_err(error)?, dates })
    }
    pub async fn checkin_leaderboard(&self) -> Result<serde_json::Value, AppError> {
        let rows = sqlx::query("SELECT c.user_hash,COUNT(*) days,MAX(c.date) last_date,CASE WHEN p.is_public=1 THEN COALESCE(NULLIF(p.nickname,''),NULLIF(p.alias,''),'Phigros Player') ELSE '匿名玩家' END nickname,COALESCE(p.is_public=1 AND p.is_sponsor=1 AND p.show_gold_nickname=1,0) AS sponsor_highlight FROM daily_checkins c LEFT JOIN user_profile p ON p.user_hash=c.user_hash LEFT JOIN leaderboard_rks l ON l.user_hash=c.user_hash WHERE COALESCE(l.is_hidden,0)=0 AND NOT EXISTS (SELECT 1 FROM publicly_restricted_users blocked WHERE blocked.user_hash=c.user_hash) GROUP BY c.user_hash ORDER BY days DESC,last_date ASC,c.user_hash ASC LIMIT 100").fetch_all(&self.pool).await.map_err(error)?;
        let items: Vec<_> = rows.iter().enumerate().map(|(i,r)| serde_json::json!({"rank":i+1,"nickname":r.get::<String,_>("nickname"),"totalDays":r.get::<i64,_>("days"),"sponsorHighlight":r.get::<bool,_>("sponsor_highlight")})).collect();
        Ok(serde_json::json!({"items":items}))
    }
    pub async fn checkin_time_leaderboard(&self, date: &str) -> Result<Vec<CheckinTimeRank>, AppError> {
        let rows = sqlx::query_as::<_, (String, i64, bool)>(
            "SELECT CASE WHEN p.is_public=1 THEN COALESCE(NULLIF(p.nickname,''),NULLIF(p.alias,''),'Phigros Player') ELSE '匿名玩家' END,
                    c.checked_in_at, COALESCE(p.is_public=1 AND p.is_sponsor=1 AND p.show_gold_nickname=1,0)
             FROM daily_checkins c
             LEFT JOIN user_profile p ON p.user_hash=c.user_hash
             LEFT JOIN leaderboard_rks l ON l.user_hash=c.user_hash
             WHERE c.date=? AND c.checked_in_at IS NOT NULL AND c.daily_order IS NOT NULL
               AND COALESCE(l.is_hidden,0)=0
               AND NOT EXISTS (SELECT 1 FROM publicly_restricted_users blocked WHERE blocked.user_hash=c.user_hash)
             ORDER BY c.checked_in_at ASC,c.daily_order ASC",
        ).bind(date).fetch_all(&self.pool).await.map_err(error)?;
        Ok(rows.into_iter().enumerate().map(|(index, (nickname, checked_in_at, sponsor_highlight))| CheckinTimeRank {
            rank: index as i64 + 1, nickname, checked_in_at, sponsor_highlight,
        }).collect())
    }

    pub(in crate::features::stats) async fn daily_checkin_counts(
        &self,
        start: &str,
        end: &str,
    ) -> Result<Vec<(String, i64)>, AppError> {
        sqlx::query_as(
            "SELECT date, COUNT(*) FROM daily_checkins
             WHERE date >= ? AND date <= ? GROUP BY date ORDER BY date",
        )
        .bind(start)
        .bind(end)
        .fetch_all(&self.pool)
        .await
        .map_err(error)
    }

    pub async fn checkin_trend(&self, start: &str, end: &str) -> Result<Vec<serde_json::Value>, AppError> {
        let rows = sqlx::query("WITH RECURSIVE dates(day) AS (SELECT ? UNION ALL SELECT date(day,'+1 day') FROM dates WHERE day < ?) SELECT day, (SELECT COUNT(*) FROM daily_checkins WHERE date=day) count, (SELECT COUNT(*) FROM (SELECT user_hash FROM leaderboard_rks WHERE date(datetime(created_at,'+8 hours'))<=day UNION SELECT user_hash FROM daily_checkins WHERE date<=day)) users FROM dates").bind(start).bind(end).fetch_all(&self.pool).await.map_err(error)?;
        Ok(rows.iter().map(|r| { let count=r.get::<i64,_>("count"); let users=r.get::<i64,_>("users"); serde_json::json!({"date":r.get::<String,_>("day"),"count":count,"totalUsers":users,"rate": if users>0 {count as f64/users as f64*100.0} else {0.0}}) }).collect())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[tokio::test]
    async fn checkin_is_idempotent_isolated_and_persistent() {
        let path = std::env::temp_dir().join(format!("checkin-{}.db",uuid::Uuid::new_v4()));
        let db=StatsStorage::connect_sqlite(path.to_str().unwrap(),false).await.unwrap(); db.init_schema().await.unwrap();
        let r=CheckinRecord{date:"2026-09-06".into(),coin:50,luck:100,quote_index:0,chart:None};
        let (a,b)=tokio::join!(db.insert_checkin("a",&r,10),db.insert_checkin("a",&r,10)); assert_ne!(a.unwrap(), b.unwrap());
        let s=db.checkin_status("a","2026-09-06","2026-09").await.unwrap();assert_eq!(s.total_coin,50);assert_eq!(s.total_days,1);assert_eq!(s.dates.len(),1);
        assert_eq!(db.checkin_status("b","2026-09-06","2026-09").await.unwrap().total_coin,0);
        let mut next=r.clone();next.date="2026-09-07".into();next.coin=15;db.insert_checkin("a",&next,20).await.unwrap();
        let reopened=StatsStorage::connect_sqlite(path.to_str().unwrap(),false).await.unwrap();
        let s=reopened.checkin_status("a","2026-09-08","2026-08").await.unwrap();assert_eq!(s.total_coin,65);assert_eq!(s.total_days,2);assert!(s.today.is_none());assert!(s.dates.is_empty());
        assert_eq!(db.checkin_status("a", "2026-09-06", "2026-09").await.unwrap().daily_order, Some(1));
        let (b, c) = tokio::join!(db.insert_checkin("b", &r, 10), db.insert_checkin("c", &r, 10));
        assert!(b.unwrap() && c.unwrap());
        db.insert_checkin("d", &r, 11).await.unwrap();
        let ranks = db.checkin_time_leaderboard("2026-09-06").await.unwrap();
        assert_eq!(ranks.iter().map(|r| (r.rank, r.checked_in_at)).collect::<Vec<_>>(),
            vec![(1, 10), (2, 10), (3, 10), (4, 11)]);
        assert_eq!(db.checkin_time_leaderboard("2026-09-07").await.unwrap()[0].rank, 1);
        assert!(db.checkin_time_leaderboard("2026-09-08").await.unwrap().is_empty());
        let legacy = CheckinRecord { date: "2026-09-09".into(), ..r.clone() };
        sqlx::query("INSERT INTO daily_checkins(user_hash,date,coin,luck,record_json) VALUES(?,?,?,?,?)")
            .bind("legacy").bind(&legacy.date).bind(legacy.coin).bind(legacy.luck)
            .bind(serde_json::to_string(&legacy).unwrap()).execute(&db.pool).await.unwrap();
        let legacy_status = db.checkin_status("legacy", &legacy.date, "2026-09").await.unwrap();
        assert!(legacy_status.today.is_some());
        assert_eq!(legacy_status.daily_order, None);
        db.insert_checkin("new", &legacy, 30).await.unwrap();
        assert_eq!(db.checkin_status("new", &legacy.date, "2026-09").await.unwrap().daily_order, Some(2));
        assert_eq!(db.checkin_time_leaderboard(&legacy.date).await.unwrap().len(), 1);
        let trend=db.checkin_trend("2026-09-05","2026-09-07").await.unwrap();assert_eq!(trend[0]["count"],0);assert_eq!(trend[1]["count"],4);
        db.pool.close().await;reopened.pool.close().await;let _=std::fs::remove_file(path);
    }
}
