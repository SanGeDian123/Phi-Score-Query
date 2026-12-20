use super::*;
use crate::{
    AppConfig,
    features::{
        auth::{
            bearer::{BearerAuthContext, SessionClaims},
            client::TapTapClient,
            qrcode_service::QrCodeService,
        },
        song::models::SongInfo,
        stats::storage::StatsStorage,
    },
    startup::chart_loader::ChartConstants,
    state::Reloadable,
};
use axum::{
    body::{Body, to_bytes},
    http::{Request, StatusCode},
};
use serde_json::{Value, json};
use std::sync::Arc;
use tower::ServiceExt;

fn rules() -> Rules {
    Rules {
        players: 2,
        bans: 1,
        picks: 2,
        pick_first: true,
        confirm: true,
        levels: vec!["IN".into(), "AT".into()],
        min_constant: 0.0,
        max_constant: 18.0,
        song_ids: None,
        min_version: None,
        max_version: None,
        sample: Some(8),
        random_count: 2,
        random_levels: vec!["AT".into()],
        random_scope: None,
    }
}

fn catalog() -> SongCatalog {
    let mut catalog = SongCatalog::default();
    for id in ["Credits.Frums", "a", "b", "c", "d", "e", "f", "g"] {
        catalog.by_id.insert(
            id.into(),
            Arc::new(SongInfo {
                id: id.into(),
                name: id.into(),
                composer: String::new(),
                illustrator: String::new(),
                chart_constants: ChartConstants {
                    ez: None,
                    hd: None,
                    in_level: Some(13.2),
                    at: Some(15.5),
                },
            }),
        );
    }
    catalog
}

#[test]
fn later_chart_uses_its_own_release_and_unknown_versions_stay_out_of_a_range() {
    let mut r = rules();
    r.sample = None;
    r.min_version = Some("3.2.0".into());
    r.max_version = r.min_version.clone();
    r.picks = 1;
    r.bans = 0;
    r.random_count = 0;
    let mut c = catalog();
    let mut other = (*c.by_id["Credits.Frums"]).clone();
    // Two fixtures within the same version are needed for a two-player pool.
    let id = RELEASES
        .iter()
        .find(|(id, vs)| id.as_str() != "Credits.Frums" && vs[3] == "3.2.0")
        .unwrap()
        .0;
    other.id = id.clone();
    c.by_id.insert(id.clone(), Arc::new(other));
    let pool = r.build_pool(&c).unwrap();
    assert!(
        pool.iter()
            .any(|chart| chart.id == "Credits.Frums" && chart.level == "AT")
    );
    assert!(
        !pool
            .iter()
            .any(|chart| chart.id == "Credits.Frums" && chart.level == "IN")
    );
    assert!(
        pool.iter()
            .all(|chart| chart.version.as_deref() == Some("3.2.0"))
    );
}

#[test]
fn pool_reserves_random_scope_and_skips_zero_quota_phases() {
    let mut r = rules();
    r.bans = 0;
    r.confirm = false;
    let charts = r.build_pool(&catalog()).unwrap();
    let mut p = Progress {
        rules: r,
        moves: vec![],
        confirmed: vec![],
    };
    assert_eq!(p.phase(2, 9, 10, 100), "waiting");
    assert_eq!(p.phase(2, 100, 10, 100), "expired");
    for seat in [1, 1, 2, 2] {
        let slot = charts
            .iter()
            .enumerate()
            .filter(|(i, _)| !p.moves.iter().any(|m| m.slot == *i))
            .min_by_key(|(_, c)| c.level == "AT")
            .unwrap()
            .0;
        let cmd = Action {
            revision: 0,
            kind: "pick".into(),
            slot: Some(slot),
        };
        p.submit(&charts, seat, p.phase(2, 10, 10, 100), &cmd)
            .unwrap();
    }
    assert_eq!(p.phase(2, 110, 10, 100), "done");
    assert_eq!(
        p.moves
            .iter()
            .filter(|m| m.kind == "random" && charts[m.slot].level == "AT")
            .count(),
        2
    );
    assert_eq!(
        p.moves.iter().map(|m| m.slot).collect::<HashSet<_>>().len(),
        6
    );
}

async fn call(
    app: &Router,
    uid: Option<&str>,
    method: &str,
    path: &str,
    body: Value,
) -> (StatusCode, Value) {
    let bearer = uid
        .map(|uid| {
            BearerAuthState::Valid(BearerAuthContext {
                token: "fixture".into(),
                claims: SessionClaims {
                    sub: uid.into(),
                    jti: "fixture".into(),
                    iss: "test".into(),
                    aud: "test".into(),
                    iat: 0,
                    exp: i64::MAX,
                },
            })
        })
        .unwrap_or_default();
    let request = Request::builder()
        .method(method)
        .uri(path)
        .extension(bearer)
        .header("content-type", "application/json")
        .body(Body::from(body.to_string()))
        .unwrap();
    let res = app.clone().oneshot(request).await.unwrap();
    let status = res.status();
    (
        status,
        serde_json::from_slice(&to_bytes(res.into_body(), 1_000_000).await.unwrap()).unwrap(),
    )
}

async fn test_room_app() -> (Router, SqlitePool) {
    let pool = sqlx::sqlite::SqlitePoolOptions::new()
        .max_connections(1)
        .connect("sqlite::memory:")
        .await
        .unwrap();
    let store = StatsStorage { pool: pool.clone() };
    store.init_schema().await.unwrap();
    let state = AppState {
        chart_constants: Reloadable::new(HashMap::new()),
        song_catalog: Reloadable::new(catalog()),
        taptap_client: Arc::new(TapTapClient::new(&AppConfig::default().taptap).unwrap()),
        qrcode_service: Arc::new(QrCodeService::default()),
        stats: None,
        stats_storage: Some(Arc::new(store)),
        render_semaphore: Arc::new(tokio::sync::Semaphore::new(1)),
        bn_image_cache: moka::future::Cache::new(1),
        song_image_cache: moka::future::Cache::new(1),
    };
    (router().with_state(state), pool)
}

#[tokio::test]
async fn private_room_password_membership_time_window_races_and_results() {
    let (app, pool) = test_room_app().await;
    let mut r = rules();
    r.random_levels = r.levels.clone();
    let mut duel = rules();
    duel.picks = 1;
    duel.random_count = 0;
    let payload = json!({"requestId":uuid::Uuid::new_v4().to_string(),"rules":duel,"starts":now()-1000,"ends":now()+3600000,"password":"","hostNickname":" 主队 "});
    let (_, room) = call(&app, Some("host"), "POST", "/bp/rooms", payload.clone()).await;
    assert_eq!(room["seat"], 1, "{room}");
    assert_eq!(room["hostRole"], "player");
    assert_eq!(room["playerNames"], json!(["主队"]));
    assert_eq!(
        room,
        call(&app, Some("host"), "POST", "/bp/rooms", payload)
            .await
            .1
    );
    let path = format!("/bp/rooms/{}", room["code"].as_str().unwrap());
    let join = format!("{path}/join");
    assert_eq!(
        call(&app, Some("host"), "POST", &join, json!({})).await.1["members"],
        1
    );
    let (_, mut view) = call(
        &app,
        Some("guest"),
        "POST",
        &join,
        json!({"nickname":"客队"}),
    )
    .await;
    assert_eq!(view["seat"], 2);
    assert!(view["hostRole"].is_null());
    for (i, kind) in ["pick", "pick", "ban", "ban", "confirm", "confirm"]
        .iter()
        .enumerate()
    {
        let user = if i % 2 == 0 { "host" } else { "guest" };
        let action = json!({"kind":kind,"slot":(i < 4).then_some(i),"revision":view["revision"]});
        let (status, next) =
            call(&app, Some(user), "POST", &format!("{path}/action"), action).await;
        assert_eq!(status, StatusCode::OK, "{next}");
        view = next;
    }
    assert_eq!(view["phase"], "done");
    assert_eq!(
        call(&app, Some("host"), "GET", &path, Value::Null).await.1["seat"],
        1
    );
    let create = json!({"requestId":uuid::Uuid::new_v4().to_string(),"rules":r,"starts":now()+60000,"ends":now()+3600000,"password":"赛程"});
    assert_eq!(
        call(&app, None, "POST", "/bp/rooms", create.clone())
            .await
            .0,
        StatusCode::UNAUTHORIZED
    );
    let (ok, created) = call(&app, Some("host"), "POST", "/bp/rooms", create.clone()).await;
    assert_eq!(ok, StatusCode::OK, "{created}");
    assert_eq!(created["seat"], 0);
    assert_eq!(created["hostRole"], "referee");
    assert_eq!(created["members"], 0);
    assert_eq!(created["charts"].as_array().unwrap().len(), 8);
    assert_eq!(
        created,
        call(&app, Some("host"), "POST", "/bp/rooms", create)
            .await
            .1
    );
    let path = format!("/bp/rooms/{}", created["code"].as_str().unwrap());
    let join = format!("{path}/join");
    let action = format!("{path}/action");
    assert_eq!(
        call(&app, Some("red"), "GET", &path, Value::Null).await.0,
        StatusCode::FORBIDDEN
    );
    let red = json!({"password":"赛程","nickname":" 红队 "});
    assert_eq!(
        call(&app, Some("host"), "POST", &join, red.clone()).await.0,
        StatusCode::FORBIDDEN
    );
    assert!(
        !call(
            &app,
            Some("red"),
            "POST",
            &join,
            json!({"password":"no","nickname":"红队"})
        )
        .await
        .0
        .is_success()
    );
    let (_, joined) = call(&app, Some("red"), "POST", &join, red).await;
    assert_eq!(joined["phase"], "waiting");
    assert_eq!(joined["seat"], 1);
    assert_eq!(joined["playerNames"], json!(["红队"]));
    assert_eq!(
        call(&app, Some("red"), "POST", &join, json!({})).await.1["members"],
        1
    );
    assert!(
        !call(
            &app,
            Some("blue"),
            "POST",
            &join,
            json!({"password":"赛程","nickname":"红队"})
        )
        .await
        .0
        .is_success()
    );
    let (_, joined) = call(
        &app,
        Some("blue"),
        "POST",
        &join,
        json!({"password":"赛程","nickname":"蓝队"}),
    )
    .await;
    assert_eq!(joined["playerNames"], json!(["红队", "蓝队"]));
    assert_eq!(joined["members"], 2);
    assert_eq!(joined["seat"], 2);
    assert!(
        !call(
            &app,
            Some("other"),
            "POST",
            &join,
            json!({"password":"赛程"})
        )
        .await
        .0
        .is_success()
    );
    let first = json!({"kind":"pick","revision":2,"slot":0});
    assert!(
        !call(&app, Some("red"), "POST", &action, first.clone())
            .await
            .0
            .is_success()
    );
    sqlx::query("UPDATE bp_rooms SET starts=?")
        .bind(now() - 10000)
        .execute(&pool)
        .await
        .unwrap();
    assert_eq!(
        call(&app, Some("host"), "POST", &action, first.clone())
            .await
            .0,
        StatusCode::FORBIDDEN
    );
    let (a, b) = tokio::join!(
        call(&app, Some("red"), "POST", &action, first.clone()),
        call(&app, Some("red"), "POST", &action, first)
    );
    assert_eq!([a.0, b.0].iter().filter(|s| s.is_success()).count(), 1);
    assert!(
        !call(
            &app,
            Some("blue"),
            "POST",
            &action,
            json!({"revision":3,"kind":"pick","slot":0})
        )
        .await
        .0
        .is_success()
    );
    for (slot, uid, kind) in [
        (1, "red", "pick"),
        (2, "blue", "pick"),
        (3, "blue", "pick"),
        (4, "red", "ban"),
        (5, "blue", "ban"),
    ] {
        let (status, body) = call(
            &app,
            Some(uid),
            "POST",
            &action,
            json!({"revision":slot+2,"kind":kind,"slot":slot}),
        )
        .await;
        assert_eq!(status, StatusCode::OK, "{body}");
    }
    let (_, partial) = call(&app, Some("host"), "GET", &path, Value::Null).await;
    assert_eq!(partial["phase"], "confirm");
    assert!(partial["charts"].is_null());
    assert_eq!(partial["moves"].as_array().unwrap().len(), 8);
    for (rev, user) in [(8, "red"), (9, "blue")] {
        assert_eq!(
            call(
                &app,
                Some(user),
                "POST",
                &action,
                json!({"revision":rev,"kind":"confirm"})
            )
            .await
            .0,
            StatusCode::OK
        );
    }
    let (_, result) = call(
        &app,
        Some("host"),
        "GET",
        &format!("{path}?full=true"),
        Value::Null,
    )
    .await;
    assert_eq!(result["phase"], "done");
    assert_eq!(result["charts"], created["charts"]);
    assert_eq!(result["playerNames"], json!(["红队", "蓝队"]));

    // Historical rooms retained their seat numbers in stored moves.
    sqlx::query("UPDATE bp_rooms SET members=?")
        .bind(r#"["host","red"]"#)
        .execute(&pool)
        .await
        .unwrap();
    let (_, history) = call(&app, Some("red"), "GET", &path, Value::Null).await;
    assert_eq!(history["phase"], "archived");
    assert_eq!(history["seat"], 2);
    assert_eq!(history["moves"], result["moves"]);
    assert!(
        !call(
            &app,
            Some("red"),
            "POST",
            &action,
            json!({"revision":10,"kind":"pick","slot":0})
        )
        .await
        .0
        .is_success()
    );
}

#[test]
fn custom_draw_is_independent_of_the_bp_sample() {
    let mut r = rules();
    r.levels = vec!["IN".into()];
    r.random_levels.clear();
    r.sample = Some(6);
    r.random_scope = Some(DrawScope {
        levels: vec!["AT".into()],
        min_constant: 15.5,
        max_constant: 15.5,
        song_ids: None,
        min_version: None,
        max_version: None,
    });
    let pool = r.build_pool(&catalog()).unwrap();
    assert_eq!(pool.iter().filter(|c| !c.draw_only).count(), 6);
    assert_eq!(
        pool.iter().filter(|c| c.draw_only && r.can_draw(c)).count(),
        8
    );
    r.random_scope.as_mut().unwrap().min_constant = 16.0;
    assert!(r.build_pool(&catalog()).is_err());
}

#[test]
fn exact_song_ranges_survive_serialization_and_sampling() {
    let mut r = rules();
    r.bans = 0;
    r.picks = 1;
    r.sample = Some(2);
    r.random_count = 1;
    r.random_levels.clear();
    r.song_ids = Some(["a".to_string()].into());
    r.random_scope = Some(DrawScope {
        levels: vec!["AT".into()],
        min_constant: 0.,
        max_constant: 18.,
        min_version: None,
        max_version: None,
        song_ids: Some(["b".to_string()].into()),
    });
    let serialized = serde_json::to_value(&r).unwrap();
    assert_eq!(serialized["songIds"], json!(["a"]));
    let mut restored: Rules = serde_json::from_value(serialized).unwrap();
    let pool = restored.build_pool(&catalog()).unwrap();
    assert_eq!(pool.len(), 3);
    assert!(pool.iter().all(|c| if c.draw_only {
        c.id == "b" && c.level == "AT"
    } else {
        c.id == "a"
    }));
    restored.song_ids = Some(["unknown".to_string()].into());
    assert!(restored.build_pool(&catalog()).is_err());
    restored.song_ids = Some(Default::default());
    assert!(restored.build_pool(&catalog()).is_err());
}

#[tokio::test]
async fn simultaneous_players_keep_every_distinct_move_and_confirmation() {
    let (app, _) = test_room_app().await;
    let mut r = rules();
    r.players = 8;
    r.bans = 0;
    r.picks = 1;
    r.random_count = 1;
    r.random_levels = r.levels.clone();
    r.sample = Some(9);
    let payload = json!({"requestId":uuid::Uuid::new_v4().to_string(),"rules":r,"starts":now()-1000,
        "ends":now()+3600000,"password":"","hostNickname":"host"});
    let (ok, room) = call(&app, Some("host"), "POST", "/bp/rooms", payload).await;
    assert_eq!(ok, StatusCode::OK, "{room}");
    let path = format!("/bp/rooms/{}", room["code"].as_str().unwrap());
    let players = ["host", "a", "b", "c", "d", "e", "f", "g"];
    for uid in &players[1..] {
        assert_eq!(
            call(&app, Some(uid), "POST", &format!("{path}/join"), json!({}))
                .await
                .0,
            StatusCode::OK
        );
    }
    for (kind, revision) in [("pick", 7), ("confirm", 15)] {
        let mut tasks = tokio::task::JoinSet::new();
        for (slot, uid) in players.iter().copied().enumerate() {
            let app = app.clone();
            let endpoint = format!("{path}/action");
            tasks.spawn(async move {
                let body =
                    json!({"revision":revision,"kind":kind,"slot":(kind=="pick").then_some(slot)});
                call(&app, Some(uid), "POST", &endpoint, body).await
            });
        }
        while let Some(result) = tasks.join_next().await {
            let (status, body) = result.unwrap();
            assert_eq!(status, StatusCode::OK, "{body}");
        }
    }
    let (_, final_view) = call(&app, Some("host"), "GET", &path, Value::Null).await;
    assert_eq!(final_view["revision"], 23);
    assert_eq!(final_view["phase"], "done");
    assert_eq!(final_view["confirmed"].as_array().unwrap().len(), 8);
    let moves = final_view["moves"].as_array().unwrap();
    assert_eq!(moves.len(), 9);
    assert_eq!(moves[8]["kind"], "random");
    assert_eq!(moves[8]["slot"], 8);
    for slot in 0..8 {
        assert!(
            moves
                .iter()
                .any(|m| m["slot"] == slot && m["seat"] == slot + 1)
        );
    }
}

#[tokio::test]
async fn simultaneous_bans_reject_only_the_collision_and_allow_reselection() {
    let (app, _) = test_room_app().await;
    let mut r = rules();
    r.pick_first = false;
    r.random_count = 0;
    let payload = json!({"requestId":uuid::Uuid::new_v4().to_string(),"rules":r,"starts":now()-1000,
        "ends":now()+3600000,"password":"","hostNickname":"host"});
    let (_, room) = call(&app, Some("host"), "POST", "/bp/rooms", payload).await;
    let path = format!("/bp/rooms/{}", room["code"].as_str().unwrap());
    let endpoint = format!("{path}/action");
    let (_, joined) = call(
        &app,
        Some("guest"),
        "POST",
        &format!("{path}/join"),
        json!({}),
    )
    .await;
    let ban = json!({"revision":joined["revision"],"kind":"ban","slot":0});
    let (a, b) = tokio::join!(
        call(&app, Some("host"), "POST", &endpoint, ban.clone()),
        call(&app, Some("guest"), "POST", &endpoint, ban)
    );
    assert_ne!(a.0.is_success(), b.0.is_success());
    let other = if a.0.is_success() { "guest" } else { "host" };
    let (status, view) = call(
        &app,
        Some(other),
        "POST",
        &endpoint,
        json!({"revision":1,"kind":"ban","slot":1}),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{view}");
    assert_eq!(view["phase"], "pick");
    assert_eq!(view["moves"].as_array().unwrap().len(), 2);
    for revision in [-1, 2, 4] {
        assert_eq!(
            call(
                &app,
                Some("host"),
                "POST",
                &endpoint,
                json!({"revision":revision,"kind":"pick","slot":2})
            )
            .await
            .0,
            StatusCode::CONFLICT
        );
    }
    let (a, b) = tokio::join!(
        call(
            &app,
            Some("host"),
            "POST",
            &endpoint,
            json!({"revision":3,"kind":"pick","slot":2})
        ),
        call(
            &app,
            Some("host"),
            "POST",
            &endpoint,
            json!({"revision":3,"kind":"pick","slot":3})
        )
    );
    assert_ne!(a.0.is_success(), b.0.is_success());
}

#[tokio::test]
async fn spectators_only_read_public_rooms_and_never_take_seats() {
    let (app, _) = test_room_app().await;
    for allowed in [false, true] {
        let mut payload = json!({"requestId":uuid::Uuid::new_v4().to_string(),"rules":rules(),"starts":now()-1,"ends":now()+3600000,"password":"player-only"});
        if !allowed {
            payload["allowSpectators"] = json!(false);
        }
        let (_, room) = call(&app, Some("host"), "POST", "/bp/rooms", payload).await;
        assert_eq!(room["allowSpectators"], allowed, "{room}");
        let path = format!("/bp/rooms/{}", room["code"].as_str().unwrap());
        let watch = format!("{path}?watch=true&full=true");
        let (status, view) = call(&app, Some("viewer"), "GET", &watch, json!({})).await;
        if !allowed {
            assert_eq!(status, StatusCode::FORBIDDEN);
            continue;
        }
        assert_eq!(status, StatusCode::OK);
        assert_eq!(view["seat"], -1);
        assert_eq!(view["spectator"], true);
        assert_eq!(view["members"], 0);
        assert!(view["charts"].is_array());
        assert!(view["hostRole"].is_null());
        assert_eq!(
            call(&app, Some("viewer"), "GET", &path, json!({})).await.0,
            StatusCode::FORBIDDEN
        );
        for kind in ["ban", "pick", "confirm"] {
            assert_eq!(
                call(
                    &app,
                    Some("viewer"),
                    "POST",
                    &format!("{path}/action"),
                    json!({"kind":kind,"revision":0,"slot":0})
                )
                .await
                .0,
                StatusCode::FORBIDDEN
            );
        }
        let (_, joined) = call(
            &app,
            Some("red"),
            "POST",
            &format!("{path}/join"),
            json!({"password":"player-only","nickname":"红队"}),
        )
        .await;
        assert_eq!(joined["seat"], 1);
        let (_, poll) = call(
            &app,
            Some("viewer"),
            "GET",
            &format!("{path}?watch=true"),
            json!({}),
        )
        .await;
        assert_eq!(poll["members"], 1);
        assert_eq!(poll["playerNames"], json!(["红队"]));
        assert_eq!(poll["revision"], joined["revision"]);
        assert!(poll["charts"].is_null());
    }
}
