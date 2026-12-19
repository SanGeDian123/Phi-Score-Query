use super::*;
use crate::startup::chart_loader::ChartConstants;
fn room(kind: &str) -> Room {
    let count = if kind == "letter" { 10 } else { 5 };
    Room {
        id: "room".into(),
        code: None,
        max_players: 8,
        kind: kind.into(),
        mode: "public".into(),
        wait_for_artwork: kind == "guess",
        phase: "waiting".into(),
        host: "a".into(),
        players: vec![
            Player {
                id: "a".into(),
                name: "玩家 1".into(),
                avatar: None,
                score: 0,
                active: true,
                last_action: 0,
                supports_rematch: false,
            },
            Player {
                id: "b".into(),
                name: "玩家 2".into(),
                avatar: None,
                score: 0,
                active: true,
                last_action: 0,
                supports_rematch: false,
            },
        ],
        puzzles: (0..count)
            .map(|i| Puzzle {
                song: Arc::new(SongInfo {
                    id: format!("song-{i}"),
                    name: format!("Reimei {i} 星"),
                    composer: "test".into(),
                    illustrator: "test".into(),
                    chart_constants: ChartConstants {
                        ez: None,
                        hd: None,
                        in_level: None,
                        at: None,
                    },
                }),
                aliases: vec![format!("别名{i}")],
                artwork: None,
                solved_by: None,
                initials: Vec::new(),
            })
            .collect(),
        opened: HashSet::new(),
        round: 1,
        started: 0,
        deadline: None,
        expires: 9999999,
        stage: 0,
        crop: (0.0, 0.0),
        reason: None,
        revision: 1,
        ready: HashSet::new(),
        artwork_ready: HashSet::new(),
        final_result: None,
        scopes: Vec::new(),
        rematch_enabled: false,
        match_number: 1,
        result_id: "room".into(),
    }
}
fn begin_ready(r: &mut Room, time: i64) {
    begin(r, time);
    if r.kind == "guess" {
        let ids: Vec<_> = r.players.iter().filter(|p| p.active).map(|p| p.id.clone()).collect();
        let round = r.round;
        for id in ids { apply(r, &id, &cmd("artwork_ready", "", Some(round)), time).unwrap(); }
    }
}
fn cmd(action: &str, text: &str, slot: Option<usize>) -> Action {
    Action {
        action: action.into(),
        text: text.into(),
        slot,
        expected_round: None,
        expected_match: None,
        song_count: None,
    }
}
#[test]
fn delayed_guess_actions_never_apply_to_a_new_round() {
    let mut r = room("guess");
    begin_ready(&mut r, 1000);
    let mut answer = cmd("answer", "Reimei", None);
    answer.expected_round = Some(1);
    apply(&mut r, "a", &answer, 2000).unwrap();
    let revision = r.revision;
    assert_eq!(apply(&mut r, "b", &answer, 2001).unwrap().as_deref(), Some("本轮已结束"));
    assert_eq!(r.revision, revision);
    assert_eq!(r.players.iter().map(|p| p.score).sum::<u32>(), 100);
    let mut next = cmd("next", "", None);
    next.expected_round = Some(1);
    apply(&mut r, "a", &next, 3000).unwrap();
    apply(&mut r, "b", &next, 3001).unwrap();
    assert_eq!(r.round, 2);
    apply(&mut r, "b", &next, 3002).unwrap();
    assert!(r.ready.is_empty());
    begin_ready(&mut r, 4000);
    assert_eq!(apply(&mut r, "b", &answer, 5000).unwrap().as_deref(), Some("轮次已更新"));
    assert!(r.puzzles[1].solved_by.is_none());
    assert_eq!(r.players[1].score, 0);
}

#[tokio::test]
async fn eight_simultaneous_guess_answers_return_one_winner_and_current_state() {
    use axum::http::StatusCode;
    use serde_json::json;
    let (app, root) = test_app();
    let mut r = room("guess");
    r.id = Uuid::new_v4().to_string();
    r.mode = "room".into();
    for i in 2..8 {
        let mut player = r.players[0].clone();
        player.id = format!("player-{i}");
        r.players.push(player);
    }
    begin_ready(&mut r, now());
    let id = r.id.clone();
    let users: Vec<_> = r.players.iter().map(|p| p.id.clone()).collect();
    ROOMS.lock().await.insert(id.clone(), r);
    let path = format!("/games/music/{id}/action");
    for round in [1, 5] {
        if round == 5 {
            let mut rooms = ROOMS.lock().await;
            let room = rooms.get_mut(&id).unwrap();
            room.round = 5;
            for player in &mut room.players { player.last_action = 0; }
            begin_ready(room, now());
        }
        let replies = futures_util::future::join_all(users.iter().map(|uid| {
            call(&app, Some(uid), "POST", &path, json!({"action":"answer","text":"Reimei","expectedRound":round}))
        })).await;
        assert!(replies.iter().all(|reply| reply.0 == StatusCode::OK));
        assert_eq!(replies.iter().filter(|(_, body)| body["feedback"].as_str().is_some_and(|text| text.starts_with("答对了"))).count(), 1);
        for (_, body) in replies {
            assert_eq!(body["phase"], if round == 5 { "finished" } else { "round_result" });
            let total: u64 = body["players"].as_array().unwrap().iter().map(|p| p["score"].as_u64().unwrap()).sum();
            assert_eq!(total, if round == 5 { 200 } else { 100 });
        }
    }
    ROOMS.lock().await.remove(&id);
    std::fs::remove_dir_all(root).unwrap();
}

#[tokio::test]
async fn simultaneous_legacy_artwork_requests_share_generation_and_cache() {
    let path = std::env::temp_dir().join(format!("guess-clue-{}.png", Uuid::new_v4()));
    image::RgbImage::from_pixel(320, 180, image::Rgb([90, 120, 180])).save(&path).unwrap();
    let results = futures_util::future::join_all((0..8).map(|_| prepared_clue(path.clone(), 0, (0.2, 0.8), false))).await;
    let first = results[0].as_ref().unwrap();
    assert!(results.iter().all(|result| result.as_ref().is_ok_and(|bytes| bytes.as_ptr() == first.as_ptr())));
    std::fs::remove_file(&path).unwrap();
    assert_eq!(&prepared_clue(path.clone(), 0, (0.2, 0.8), false).await.unwrap(), first);
    assert!(prepared_clue(path, 1, (0.2, 0.8), false).await.is_err());
}
#[test]
fn waiting_hides_questions_and_membership_is_required() {
    let mut r = room("letter");
    assert!(view(&r, "a", 0, None).puzzles.is_empty());
    assert!(apply(&mut r, "b", &cmd("start", "", None), 1000).is_err());
    begin_ready(&mut r, 1000);
    let v = view(&r, "a", 1000, None);
    assert!(v.puzzles.iter().all(|p| p.answer.is_none()));
    assert!(!serde_json::to_string(&v).unwrap().contains("song-0"));
    assert!(!serde_json::to_string(&v).unwrap().contains("Reimei"));
    assert!(member(&r, "outsider").is_err());
}
#[test]
fn unicode_and_case_reveal_shared_board_without_awarding_points() {
    let mut r = room("letter");
    begin_ready(&mut r, 1000);
    apply(&mut r, "a", &cmd("reveal", "E", None), 2000).unwrap();
    assert!(view(&r, "b", 2000, None).puzzles[0].masked.contains('e'));
    apply(&mut r, "b", &cmd("reveal", "星", None), 3000).unwrap();
    assert!(view(&r, "a", 3000, None).puzzles[0].masked.contains('星'));
    assert_eq!(r.players[0].score, 0);
    assert!(apply(&mut r, "a", &cmd("reveal", "e", None), 4000).is_err());
}

#[test]
fn roman_and_pinyin_initials_reveal_the_original_characters_except_cai_and_guang() {
    let mut r = room("letter");
    for (puzzle, name) in r.puzzles.iter_mut().zip(["重生", "雪降り、メリクリ", "彩", "光", "もぺもぺ", "シティ"]) {
        Arc::make_mut(&mut puzzle.song).name = name.into();
        puzzle.initials = initials::initials(&puzzle.song);
    }
    begin(&mut r, 1000);
    for (index, key) in ["Ｃ", "Y", "P", "G", "H", "S", "T"].into_iter().enumerate() {
        apply(&mut r, "a", &cmd("reveal", key, None), 2000 + 1000 * index as i64).unwrap();
    }
    let v = view(&r, "b", 10000, None);
    let masked: Vec<_> = v.puzzles.iter().take(6).map(|p| p.masked.as_str()).collect();
    assert_eq!(masked, ["重生", "雪*******", "*", "*", "*ぺ*ぺ", "シティ"]);
    assert_eq!(v.puzzles[0].answer.as_deref(), Some("重生"));
    assert!(v.puzzles[5].answer.is_some());
    assert_eq!(v.players[0].score, 0);
    apply(&mut r, "b", &cmd("reveal", "彩", None), 10000).unwrap();
    apply(&mut r, "b", &cmd("reveal", "光", None), 11000).unwrap();
    let v = view(&r, "a", 11000, None);
    assert_eq!(v.puzzles[2].answer.as_deref(), Some("彩"));
    assert_eq!(v.puzzles[3].answer.as_deref(), Some("光"));
}
#[test]
fn correct_alias_scores_once_and_wrong_answer_never_leaks_answer() {
    let mut r = room("letter");
    begin_ready(&mut r, 1000);
    assert_eq!(
        apply(&mut r, "a", &cmd("answer", "wrong", Some(1)), 2000)
            .unwrap()
            .unwrap(),
        "还没猜对，再试一次"
    );
    apply(&mut r, "b", &cmd("answer", "别名0", Some(1)), 2100).unwrap();
    assert_eq!(r.players[1].score, 1);
    assert!(apply(&mut r, "a", &cmd("answer", "别名0", Some(1)), 4000).is_err());
    assert_eq!(r.players[0].score, 0);
}
#[test]
fn answers_accept_case_width_punctuation_and_partial_names_or_aliases() {
    for kind in ["letter", "guess"] {
        for input in ["ＲＥＩＭＥＩ０星", "REI-MEI (0) 星", "reimei", "别名"] {
            let mut r=room(kind);begin_ready(&mut r,1000);
            let result=apply(&mut r,"a",&cmd("answer",input,Some(1)),2000).unwrap().unwrap();
            assert!(result.starts_with("答对了"),"{kind}: {input}");
            assert!(r.players[0].score>0);
        }
    }
}
#[test]
fn answer_fragments_do_not_match_empty_symbols_unrelated_text_or_id_fragments() {
    let mut r=room("letter");begin_ready(&mut r,1000);
    let p=&r.puzzles[0];
    for input in ["", "　！？－", "r", "song", "unrelated"] {assert!(!answer_matches(p,input),"{input}");}
    assert!(answer_matches(p,"ＳＯＮＧ－０"));
    r.puzzles[0].aliases.push("X".into());
    assert!(answer_matches(&r.puzzles[0],"ｘ"));
}
#[test]
fn answer_normalization_handles_unicode_and_does_not_change_scoring_rules() {
    assert_eq!(answer_key("　Ｒｅ：Ｄｒｅａｍ（ＶＩＰ）！　"),"redreamvip");
    let mut r=room("letter");begin_ready(&mut r,1000);
    apply(&mut r,"a",&cmd("answer","reimei",Some(1)),2000).unwrap();
    assert_eq!(r.players[0].score,1);
    assert!(apply(&mut r,"b",&cmd("answer","ＲＥＩＭＥＩ",Some(1)),4000).is_err());
    assert_eq!(r.players[1].score,0);
}
#[test]
fn guess_stage_timeout_and_next_never_expose_future_answers() {
    let mut r = room("guess");
    begin_ready(&mut r, 1000);
    advance(&mut r, 61000);
    assert_eq!(r.stage, 3);
    assert_eq!(view(&r, "a", 61000, None).puzzles.len(), 1);
    apply(&mut r, "a", &cmd("answer", "Reimei0星", None), 62000).unwrap();
    assert_eq!(r.players[0].score, 79);
    assert_eq!(r.phase, "round_result");
    apply(&mut r, "b", &cmd("next", "", None), 63000).unwrap();
    assert_eq!(r.phase, "round_result");
    assert!(view(&r, "b", 63000, None).my_round_ready);
    assert!(view(&r, "a", 63000, None).opponent_round_ready);
    apply(&mut r, "a", &cmd("next", "", None), 64000).unwrap();
    assert_eq!(r.round, 2);
    assert_eq!(r.stage, 0);
    let v = view(&r, "a", 64000, None);
    assert!(v.puzzles[0].answer.is_some());
    assert!(v.puzzles[1].answer.is_none());
    assert_eq!(r.phase, "loading");
    apply(&mut r, "a", &cmd("artwork_ready", "", Some(2)), 65000).unwrap();
    apply(&mut r, "b", &cmd("artwork_ready", "", Some(2)), 65000).unwrap();
    advance(&mut r, 65000 + GUESS_MS);
    assert_eq!(r.phase, "round_result");
    assert_eq!(r.reason.as_deref(), Some("timeout"));
}
#[test]
fn end_timeout_and_leave_have_consistent_results() {
    let mut r = room("letter");
    begin_ready(&mut r, 1000);
    advance(&mut r, 1000 + LETTER_MS);
    assert_eq!(r.phase, "finished");
    assert!(
        view(&r, "a", 1000 + LETTER_MS, None)
            .puzzles
            .iter()
            .all(|p| p.answer.is_some())
    );
    let mut r = room("letter");
    begin_ready(&mut r, 1000);
    apply(&mut r, "a", &cmd("leave", "", None), 2000).unwrap();
    assert_eq!(r.phase, "finished");
    assert!(member(&r, "a").is_err());
}
#[test]
fn hint_reveals_existing_symbol_and_throttles_player() {
    let mut r = room("letter");
    begin_ready(&mut r, 1000);
    apply(&mut r, "a", &cmd("hint", "", None), 2000).unwrap();
    assert_eq!(r.opened.len(), 1);
    assert!(apply(&mut r, "a", &cmd("hint", "", None), 2200).is_err());
    assert!(r.puzzles.iter().any(|p| {
        p.song
            .name
            .to_lowercase()
            .contains(r.opened.iter().next().unwrap())
    }));
}

#[test]
fn rendered_artwork_contains_only_server_selected_crop() {
    let root = std::env::temp_dir().join(format!("psq-game-art-{}", Uuid::new_v4()));
    std::fs::create_dir_all(&root).unwrap();
    let source = root.join("test.png");
    let image = image::RgbImage::from_fn(960, 540, |x, y| {
        image::Rgb([(x % 255) as u8, (y % 255) as u8, 100])
    });
    image.save(&source).unwrap();
    let early = render_art(&source, 0, (0.4, 0.6), false).unwrap();
    let late = render_art(&source, 8, (0.4, 0.6), false).unwrap();
    let full = render_art(&source, 0, (0.4, 0.6), true).unwrap();
    let decoded = image::load_from_memory(&early).unwrap();
    assert_eq!((decoded.width(), decoded.height()), (720, 405));
    assert_ne!(early, late);
    assert_ne!(early, full);
    // Optional preview output uses exactly the production crop renderer, never a UI approximation.
    if let (Ok(asset), Ok(out)) = (
        std::env::var("PSQ_GAME_PREVIEW_SOURCE"),
        std::env::var("PSQ_GAME_PREVIEW_OUTPUT"),
    ) {
        std::fs::create_dir_all(&out).unwrap();
        for (name, stage, reveal) in [
            ("art-early.png", 0, false),
            ("art-late.png", 7, false),
            ("art-answer.png", 0, true),
        ] {
            std::fs::write(
                std::path::Path::new(&out).join(name),
                render_art(std::path::Path::new(&asset), stage, (0.42, 0.5), reveal).unwrap(),
            )
            .unwrap();
        }
    }
    std::fs::remove_file(source).unwrap();
    std::fs::remove_dir(root).unwrap();
}

#[test]
fn revealing_a_whole_title_does_not_allow_free_points() {
    let mut r = room("letter");
    begin_ready(&mut r, 1000);
    for c in "Reimei0123456789星".chars() {
        r.opened.insert(c.to_lowercase().collect());
    }
    assert!(view(&r, "a", 2000, None).puzzles[0].answer.is_some());
    assert!(apply(&mut r, "a", &cmd("answer", "别名0", Some(1)), 2000).is_err());
    // A last hint/reveal ends the board once every remaining title is visible.
    r.opened.remove("星");
    apply(&mut r, "a", &cmd("reveal", "星", None), 3000).unwrap();
    assert_eq!(r.phase, "finished");
    assert_eq!(r.reason.as_deref(), Some("all_revealed"));
    assert_eq!(r.players[0].score, 0);
}

fn test_app() -> (Router, PathBuf) {
    test_app_with_scopes(&[])
}

fn test_app_with_scopes(scopes: &[&str]) -> (Router, PathBuf) {
    use crate::{
        features::auth::{client::TapTapClient, qrcode_service::QrCodeService},
        state::Reloadable,
    };
    let root = std::env::temp_dir().join(format!("psq-direct-match-{}", Uuid::new_v4()));
    std::fs::create_dir_all(root.join("ill")).unwrap();
    let mut config = AppConfig::default();
    config.resources.base_path = root.to_string_lossy().into_owned();
    config.resources.illustration_folder = String::new();
    let mut catalog = SongCatalog::default();
    let mut songs: Vec<_> = room("letter").puzzles.into_iter().map(|puzzle| puzzle.song).collect();
    for (&id, _) in SONG_SCOPES.iter().filter(|(_, scope)| scopes.contains(scope)) {
        let mut song = (*songs[0]).clone();
        song.id = id.into();
        song.name = id.into();
        songs.push(Arc::new(song));
    }
    for song in songs {
        image::RgbImage::from_pixel(16, 9, image::Rgb([100, 150, 200]))
            .save(root.join("ill").join(format!("{}.png", song.id)))
            .unwrap();
        catalog.by_id.insert(song.id.clone(), song);
    }
    let state = AppState {
        chart_constants: Reloadable::new(HashMap::new()),
        song_catalog: Reloadable::new(catalog),
        taptap_client: Arc::new(TapTapClient::new(&config.taptap).unwrap()),
        qrcode_service: Arc::new(QrCodeService::default()),
        stats: None,
        stats_storage: None,
        render_semaphore: Arc::new(Semaphore::new(1)),
        bn_image_cache: moka::future::Cache::new(16),
        song_image_cache: moka::future::Cache::new(16),
    };
    (router(&config).with_state(state), root)
}

#[tokio::test]
async fn single_and_rizline_scopes_share_the_five_distinct_songs_rule() {
    use axum::http::StatusCode;
    use serde_json::json;
    let (app, root) = test_app_with_scopes(&["Single", "Rizline"]);
    let uid = Uuid::new_v4().to_string();
    let (status, options) = call(&app, Some(&uid), "GET", "/games/music/scopes", json!(null)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(options, json!([
        {"id":"Rizline","isMain":false,"songCount":4},
        {"id":"Single","isMain":false,"songCount":142}
    ]));
    assert_eq!(SONG_SCOPES.get("FrozenHeart.A39沙包P"), Some(&"Rizline"));
    for (scopes, expected) in [
        (vec!["Rizline"], StatusCode::UNPROCESSABLE_ENTITY),
        (vec!["Single"], StatusCode::OK),
        (vec!["Single","Rizline"], StatusCode::OK),
    ] {
        let user = Uuid::new_v4().to_string();
        let (status, game) = call(&app, Some(&user), "POST", "/games/music",
            json!({"kind":"guess","mode":"single","scopes":scopes})).await;
        assert_eq!(status, expected);
        if status == StatusCode::OK {
            let room = ROOMS.lock().await.remove(game["gameId"].as_str().unwrap()).unwrap();
            let ids: HashSet<_> = room.puzzles.iter().map(|p| p.song.id.as_str()).collect();
            assert_eq!(ids.len(), 5);
            assert!(ids.iter().all(|id| scopes.contains(&SONG_SCOPES[id])));
        }
    }
    std::fs::remove_dir_all(root).unwrap();
}

#[tokio::test]
async fn scoped_guess_draws_five_songs_and_matches_only_the_same_scope() {
    use axum::http::StatusCode;
    use serde_json::json;
    let (app, root) = test_app_with_scopes(&["Chapter 5", "HyuN"]);
    let prefix = Uuid::new_v4().to_string();
    let a = format!("{prefix}-a");
    let b = format!("{prefix}-b");
    let c = format!("{prefix}-c");
    let (status, options) = call(&app, Some(&a), "GET", "/games/music/scopes", json!(null)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(options, json!([
        {"id":"Chapter 5","isMain":true,"songCount":7},
        {"id":"HyuN","isMain":false,"songCount":3}
    ]));
    let (status, _) = call(&app, Some(&a), "POST", "/games/music",
        json!({"kind":"guess","mode":"single","scopes":["HyuN"]})).await;
    assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY);
    let (status, scoped) = call(&app, Some(&a), "POST", "/games/music",
        json!({"kind":"guess","mode":"public","scopes":["HyuN","Chapter 5"]})).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(scoped["phase"], "waiting");
    let (_, other) = call(&app, Some(&b), "POST", "/games/music",
        json!({"kind":"guess","mode":"public","scopes":["Chapter 5"]})).await;
    assert_eq!(other["phase"], "waiting");
    let (_, paired) = call(&app, Some(&c), "POST", "/games/music",
        json!({"kind":"guess","mode":"public","scopes":["Chapter 5","HyuN","Chapter 5"]})).await;
    assert_eq!(paired["gameId"], scoped["gameId"]);
    assert_eq!(paired["phase"], "playing");
    let mut rooms = ROOMS.lock().await;
    for (reply, allowed) in [(scoped, vec!["Chapter 5", "HyuN"]), (other, vec!["Chapter 5"])] {
        let room = rooms.remove(reply["gameId"].as_str().unwrap()).unwrap();
        assert_eq!(room.puzzles.len(), 5);
        assert!(room.puzzles.iter().all(|p| allowed.contains(&SONG_SCOPES[p.song.id.as_str()])));
    }
    drop(rooms);
    std::fs::remove_dir_all(root).unwrap();
}

#[tokio::test]
async fn room_rematch_retains_members_and_cannot_reuse_an_old_match_action() {
    use axum::http::StatusCode;
    use serde_json::json;
    let (app, root) = test_app();
    let prefix = Uuid::new_v4().to_string();
    let host = format!("{prefix}-host");
    let guest = format!("{prefix}-guest");
    let (_, lobby) = call(&app, Some(&host), "POST", "/games/music",
        json!({"kind":"letter","mode":"room","songCount":4,"rematchEnabled":true})).await;
    let id = lobby["gameId"].as_str().unwrap();
    let path = format!("/games/music/{id}");
    let action_path = format!("{path}/action");
    let code = lobby["roomCode"].as_str().unwrap();
    let (status, _) = call(&app, Some(&guest), "POST", &format!("/games/music/join/{code}"),
        json!({"rematchEnabled":true})).await;
    assert_eq!(status, StatusCode::OK);
    call(&app, Some(&host), "POST", &action_path, json!({"action":"start","expectedMatch":1})).await;
    call(&app, Some(&guest), "POST", &action_path, json!({"action":"answer","text":"Reimei","slot":1,"expectedMatch":1})).await;
    call(&app, Some(&host), "POST", &action_path, json!({"action":"end","expectedMatch":1})).await;
    let restart = json!({"action":"rematch","expectedMatch":1,"songCount":7});
    let (status, _) = call(&app, Some(&guest), "POST", &action_path, restart.clone()).await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    let (first, second) = tokio::join!(
        call(&app, Some(&host), "POST", &action_path, restart.clone()),
        call(&app, Some(&host), "POST", &action_path, restart)
    );
    for (status, snapshot) in [first, second] {
        assert_eq!(status, StatusCode::OK);
        assert_eq!(snapshot["phase"], "playing");
        assert_eq!(snapshot["matchNumber"], 2);
        assert_eq!(snapshot["gameId"], id);
        assert_eq!(snapshot["roomCode"], code);
        assert_eq!(snapshot["songCount"], 7);
        assert_eq!(snapshot["opened"], json!([]));
        assert!(snapshot["players"].as_array().unwrap().iter().all(|p| p["score"] == 0));
    }
    let (_, stale) = call(&app, Some(&guest), "POST", &action_path,
        json!({"action":"answer","text":"Reimei","slot":1,"expectedMatch":1})).await;
    assert_eq!(stale["feedback"], "对局已更新");
    assert_eq!(stale["players"][1]["score"], 0);
    let (_, polled) = call(&app, Some(&guest), "GET", &path, json!(null)).await;
    assert_eq!(polled["matchNumber"], 2);
    assert_eq!(polled["players"].as_array().unwrap().len(), 2);
    let room = ROOMS.lock().await.remove(id).unwrap();
    assert_ne!(room.result_id, id);
    std::fs::remove_dir_all(root).unwrap();
}

#[tokio::test]
async fn full_artwork_source_is_current_round_member_only_and_reused_across_stages() {
    use serde_json::json;
    use axum::http::StatusCode;
    let (app,root)=test_app();
    let uid=Uuid::new_v4().to_string();
    let (_,game)=call(&app,Some(&uid),"POST","/games/music",json!({"kind":"guess","mode":"single","waitForArtwork":true})).await;
    let id=game["gameId"].as_str().unwrap();
    assert_eq!(game["phase"],"loading");
    assert_eq!(game["artworkSource"]["round"],1);
    assert_eq!(game["artworkSource"].as_object().unwrap().len(),4);
    let song = ROOMS.lock().await.get(id).unwrap().puzzles[0].song.id.clone();
    assert_eq!(game["artworkSource"]["thumbnailKey"],thumbnail_key(id,1,1,&song));
    assert_ne!(thumbnail_key(id,1,1,&song), thumbnail_key(id,2,1,&song));
    assert_eq!(thumbnail_key("game",1,1,"PierrotFixer.ルゼ"),"f54196765860cf2b58735c8088ab2aa0");
    let base=format!("/games/music/{id}/artwork");
    let path=format!("{base}?source=full&round=1");
    assert_eq!(call(&app,None,"GET",&path,json!({})).await.0,StatusCode::UNAUTHORIZED);
    assert_ne!(call(&app,Some("not-a-member"),"GET",&path,json!({})).await.0,StatusCode::OK);
    assert_eq!(call(&app,Some(&uid),"GET",&format!("{base}?source=full&round=2"),json!({})).await.0,StatusCode::CONFLICT);
    assert_eq!(call(&app,Some(&uid),"GET",&path,json!({})).await.0,StatusCode::OK);
    let source_path=ROOMS.lock().await.get(id).unwrap().puzzles[0].artwork.clone().unwrap();
    let cache_key=artwork_cache_key(&source_path);
    let cached=ART_SOURCES.get(&cache_key).await.unwrap();
    assert!(cached.starts_with(&[0xff,0xd8]));
    let decoded=image::load_from_memory(&cached).unwrap();
    assert_eq!((decoded.width(),decoded.height()),(960,540));
    // Legacy clients retain the cropped endpoint.
    assert_eq!(call(&app,Some(&uid),"GET",&base,json!({})).await.0,StatusCode::OK);
    let artwork={
        let mut rooms=ROOMS.lock().await;
        let room=rooms.get_mut(id).unwrap();
        room.stage=7;
        room.puzzles[0].artwork.clone().unwrap()
    };
    assert!(artwork.starts_with(&root));
    std::fs::remove_file(artwork).unwrap();
    assert_eq!(call(&app,Some(&uid),"GET",&path,json!({})).await.0,StatusCode::OK);
    assert_ne!(call(&app,Some("not-a-member"),"GET",&path,json!({})).await.0,StatusCode::OK);
    ROOMS.lock().await.remove(id);
    ART_SOURCES.invalidate(&cache_key).await;
    std::fs::remove_dir_all(root).unwrap();
}
async fn call(
    app: &Router,
    uid: Option<&str>,
    method: &str,
    path: &str,
    body: serde_json::Value,
) -> (axum::http::StatusCode, serde_json::Value) {
    use crate::features::auth::bearer::{BearerAuthContext, SessionClaims};
    use tower::ServiceExt;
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
    let mut req = axum::http::Request::builder()
        .method(method)
        .uri(path)
        .header("content-type", "application/json")
        .body(axum::body::Body::from(body.to_string()))
        .unwrap();
    req.extensions_mut().insert(bearer);
    let res = app.clone().oneshot(req).await.unwrap();
    let status = res.status();
    let bytes = axum::body::to_bytes(res.into_body(), 2 * 1024 * 1024)
        .await
        .unwrap();
    (status, serde_json::from_slice(&bytes).unwrap_or_default())
}
#[tokio::test]
async fn direct_matching_is_atomic_separate_by_kind_and_requires_no_room_code() {
    use axum::http::StatusCode;
    use serde_json::json;
    let (app, root) = test_app();
    let prefix = Uuid::new_v4().to_string();
    let a = format!("{prefix}-a");
    let b = format!("{prefix}-b");
    let c = format!("{prefix}-c");
    let d = format!("{prefix}-d");
    let e = format!("{prefix}-e");
    let f = format!("{prefix}-f");
    let request = json!({"kind":"letter","mode":"public"});
    let (status, waiting) = call(&app, Some(&a), "POST", "/games/music", request.clone()).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(waiting["phase"], "waiting");
    assert_eq!(waiting["deadlineAtEpochMs"].as_i64().unwrap() - waiting["serverNowEpochMs"].as_i64().unwrap(), 300_000);
    assert_eq!(waiting["puzzles"], json!([]));
    assert!(waiting["roomCode"].is_null());
    let id = waiting["gameId"].as_str().unwrap();
    let base = format!("/games/music/{id}");
    let (_, again) = call(&app, Some(&a), "POST", "/games/music", request.clone()).await;
    assert_eq!(again["gameId"], waiting["gameId"]);
    assert_eq!(again["deadlineAtEpochMs"], waiting["deadlineAtEpochMs"]);
    let (_, other_kind) = call(
        &app,
        Some(&b),
        "POST",
        "/games/music",
        json!({"kind":"guess","mode":"public","waitForArtwork":true}),
    )
    .await;
    assert_ne!(other_kind["gameId"], waiting["gameId"]);
    assert_eq!(other_kind["phase"], "waiting");
    let (_, matched) = call(&app, Some(&c), "POST", "/games/music", request.clone()).await;
    assert_eq!(matched["gameId"], waiting["gameId"]);
    assert_eq!(matched["phase"], "playing");
    assert_eq!(matched["players"].as_array().unwrap().len(), 2);
    assert!(
        matched["puzzles"][0]["masked"]
            .as_str()
            .unwrap()
            .contains('*')
    );
    assert_eq!(matched["puzzles"][0]["answer"], json!(null));
    assert_eq!(
        call(&app, None, "GET", &base, json!({})).await.0,
        StatusCode::UNAUTHORIZED
    );
    assert_eq!(
        call(&app, Some("outsider"), "GET", &base, json!({}))
            .await
            .0,
        StatusCode::FORBIDDEN
    );
    let (_, third) = call(&app, Some(&d), "POST", "/games/music", request.clone()).await;
    assert_eq!(third["phase"], "waiting");
    assert_ne!(third["gameId"], waiting["gameId"]);
    let third_id = third["gameId"].as_str().unwrap();
    call(
        &app,
        Some(&d),
        "POST",
        &format!("/games/music/{third_id}/action"),
        json!({"action":"leave"}),
    )
    .await;
    let (_, fourth) = call(&app, Some(&e), "POST", "/games/music", request).await;
    assert_eq!(fourth["phase"], "waiting");
    assert_ne!(fourth["gameId"], third["gameId"]);
    let fourth_id = fourth["gameId"].as_str().unwrap();
    ROOMS.lock().await.get_mut(fourth_id).unwrap().deadline = Some(now() - 1);
    let (_, expired) = call(
        &app,
        Some(&e),
        "GET",
        &format!("/games/music/{fourth_id}"),
        json!({}),
    )
    .await;
    assert_eq!(expired["finishReason"], "match_timeout");
    assert_eq!(expired["puzzles"], json!([]));
    let answer = {
        ROOMS.lock().await.get(id).unwrap().puzzles[0]
            .song
            .name
            .clone()
    };
    let action = format!("{base}/action");
    let body = json!({"action":"answer","slot":1,"text":answer});
    let (first, second) = tokio::join!(
        call(&app, Some(&a), "POST", &action, body.clone()),
        call(&app, Some(&c), "POST", &action, body)
    );
    assert_eq!(
        [first.0, second.0]
            .iter()
            .filter(|s| **s == StatusCode::OK)
            .count(),
        1
    );
    let (_, current) = call(&app, Some(&a), "GET", &base, json!({})).await;
    assert_eq!(
        current["players"]
            .as_array()
            .unwrap()
            .iter()
            .map(|p| p["score"].as_u64().unwrap())
            .sum::<u64>(),
        1
    );
    // Guess has its own queue and starts automatically with the second participant.
    let (_, guess) = call(
        &app,
        Some(&f),
        "POST",
        "/games/music",
        json!({"kind":"guess","mode":"public","waitForArtwork":true}),
    )
    .await;
    assert_eq!(guess["gameId"], other_kind["gameId"]);
    assert_eq!(guess["phase"], "loading");
    assert!(guess["deadlineAtEpochMs"].is_null());
    let guess_id = guess["gameId"].as_str().unwrap();
    let guess_action = format!("/games/music/{guess_id}/action");
    call(&app, Some(&b), "POST", &guess_action, json!({"action":"artwork_ready","slot":1})).await;
    let (_, loaded) = call(&app, Some(&f), "POST", &guess_action, json!({"action":"artwork_ready","slot":1})).await;
    assert_eq!(loaded["phase"], "playing");
    let answer = {
        ROOMS.lock().await.get(guess_id).unwrap().puzzles[0]
            .song
            .name
            .clone()
    };
    call(
        &app,
        Some(&b),
        "POST",
        &guess_action,
        json!({"action":"answer","text":answer}),
    )
    .await;
    let (_, ready) = call(
        &app,
        Some(&f),
        "POST",
        &guess_action,
        json!({"action":"next"}),
    )
    .await;
    assert_eq!(ready["phase"], "round_result");
    assert_eq!(ready["myRoundReady"], true);
    let (_, next) = call(
        &app,
        Some(&b),
        "POST",
        &guess_action,
        json!({"action":"next"}),
    )
    .await;
    assert_eq!(next["phase"], "loading");
    assert_eq!(next["round"], 2);
    assert_eq!(next["myRoundReady"], false);
    call(&app, Some(&a), "POST", &action, json!({"action":"leave"})).await;
    let (_, left) = call(&app, Some(&c), "GET", &base, json!({})).await;
    assert_eq!(left["finishReason"], "player_left");
    for game_id in [id, guess_id, third_id, fourth_id] {
        ROOMS.lock().await.remove(game_id);
    }
    for i in 0..10 {
        std::fs::remove_file(root.join("ill").join(format!("song-{i}.png"))).unwrap();
    }
    std::fs::remove_dir(root.join("ill")).unwrap();
    std::fs::remove_dir(root).unwrap();
}

#[test]
fn hidden_characters_use_asterisks_without_confusing_literal_asterisks() {
    let mut r = room("letter");
    begin_ready(&mut r, 1000);
    r.puzzles[0].song = Arc::new(SongInfo {
        name: "A* B".into(),
        ..(*r.puzzles[0].song).clone()
    });
    assert_eq!(view(&r, "a", 1000, None).puzzles[0].masked, "** *");
    apply(&mut r, "a", &cmd("reveal", "*", None), 2000).unwrap();
    assert!(!fully_open(&r.puzzles[0], &r.opened));
    assert!(view(&r, "a", 2000, None).puzzles[0].answer.is_none());
    apply(&mut r, "a", &cmd("reveal", "A", None), 3000).unwrap();
    assert_eq!(view(&r, "a", 3000, None).puzzles[0].masked, "A* *");
}

#[tokio::test]
async fn custom_count_and_private_room_still_coexist_with_direct_matching() {
    use serde_json::json;
    let (app, root) = test_app();
    let uid = uuid::Uuid::new_v4().to_string();
    let (_, solo) = call(
        &app,
        Some(&uid),
        "POST",
        "/games/music",
        json!({"kind":"letter","mode":"single","songCount":3}),
    )
    .await;
    assert_eq!(solo["puzzles"].as_array().unwrap().len(), 3);
    let solo_id = solo["gameId"].as_str().unwrap();
    ROOMS.lock().await.remove(solo_id);
    let (_, lobby) = call(
        &app,
        Some(&uid),
        "POST",
        "/games/music",
        json!({"kind":"letter","mode":"room","songCount":5,"maxPlayers":4}),
    )
    .await;
    assert_eq!(lobby["phase"], "lobby");
    assert_eq!(lobby["maxPlayers"], 4);
    let code = lobby["roomCode"].as_str().unwrap();
    let id = lobby["gameId"].as_str().unwrap();
    let guest = format!("{uid}-guest");
    let (status, _) = call(
        &app,
        Some(&guest),
        "POST",
        &format!("/games/music/join/{code}"),
        json!({}),
    )
    .await;
    assert!(status.is_success());
    let (_, game) = call(
        &app,
        Some(&uid),
        "POST",
        &format!("/games/music/{id}/action"),
        json!({"action":"start"}),
    )
    .await;
    assert_eq!(game["puzzles"].as_array().unwrap().len(), 5);
    ROOMS.lock().await.remove(id);
    for i in 0..10 {
        std::fs::remove_file(root.join("ill").join(format!("song-{i}.png"))).unwrap();
    }
    std::fs::remove_dir(root.join("ill")).unwrap();
    std::fs::remove_dir(root).unwrap();
}

#[test]
fn natural_winners_are_frozen_and_solo_times_require_every_song_guessed() {
    let mut r = room("letter");
    r.mode = "single".into();
    r.players.truncate(1);
    begin_ready(&mut r, 1000);
    finish(&mut r, "all_revealed", 5000);
    assert!(result_record(&r, 5000).is_none());
    begin_ready(&mut r, 6000);
    for p in &mut r.puzzles {
        p.solved_by = Some("a".into());
    }
    r.players[0].score = 10;
    finish(&mut r, "all_solved", 9000);
    let result = result_record(&r, 9000).unwrap();
    assert_eq!(result.elapsed, 3000);
    assert_eq!(result.count, 10);
    apply(&mut r, "a", &cmd("leave", "", None), 10000).unwrap();
    assert_eq!(result_record(&r, 10000).unwrap().user, "a");
    let mut r = room("letter");
    begin_ready(&mut r, 1000);
    r.players[0].score = 1;
    r.players[1].score = 1;
    finish(&mut r, "timeout", 2000);
    assert!(result_record(&r, 2000).is_none());
    r.players[0].score = 2;
    finish(&mut r, "ended", 3000);
    assert!(result_record(&r, 3000).is_none());
}

#[test]
fn guess_wins_only_count_with_unrestricted_song_selection() {
    for mode in ["single", "public", "room"] {
        for unrestricted in [true, false] {
            let mut r = room("guess");
            r.mode = mode.into();
            if !unrestricted {
                r.scopes = vec!["Chapter 5".into()];
            }
            r.round = r.puzzles.len();
            for puzzle in &mut r.puzzles {
                puzzle.solved_by = Some("a".into());
            }
            r.players[0].score = 500;
            finish(&mut r, "correct", 2000);

            let snapshot = view(&r, "a", 2000, None);
            assert_eq!(snapshot.phase, "finished");
            assert_eq!(snapshot.players[0].score, 500);
            let record = result_record(&r, 2000);
            assert_eq!(record.as_ref().map(|r| r.user.as_str()), unrestricted.then_some("a"));
        }
    }
}

#[test]
fn guess_waits_for_every_loaded_image_and_ready_does_not_extend_time() {
    let mut r = room("guess");
    begin(&mut r, 1_000);
    assert_eq!(r.phase, "loading");
    advance(&mut r, 41_000);
    assert_eq!(r.stage, 0);
    assert!(view(&r, "a", 41_000, None).deadline_at_epoch_ms.is_none());
    assert!(view(&r, "a", 41_000, None).puzzles[0].answer.is_none());
    assert!(apply(&mut r, "a", &cmd("answer", "Reimei0星", None), 41_000).is_err());
    assert!(apply(&mut r, "a", &cmd("artwork_ready", "", Some(2)), 41_000).is_err());
    apply(&mut r, "a", &cmd("artwork_ready", "", Some(1)), 42_000).unwrap();
    assert_eq!(r.phase, "loading");
    apply(&mut r, "b", &cmd("artwork_ready", "", Some(1)), 50_000).unwrap();
    assert_eq!(r.phase, "playing");
    assert_eq!(r.started, 50_000);
    assert_eq!(r.deadline, Some(320_000));
    apply(&mut r, "a", &cmd("artwork_ready", "", Some(1)), 55_000).unwrap();
    assert_eq!(r.deadline, Some(320_000));
    advance(&mut r, 69_999);
    assert_eq!(r.stage, 0);
    advance(&mut r, 70_000);
    assert_eq!(r.stage, 1);
}
#[test]
fn missing_artwork_ready_has_a_bounded_timeout_without_a_win() {
    let mut r = room("guess");
    begin(&mut r, 1_000);
    advance(&mut r, 91_000);
    assert_eq!(r.phase, "finished");
    assert_eq!(r.reason.as_deref(), Some("artwork_timeout"));
    assert!(result_record(&r, 91_000).is_none());
}

#[test]
fn older_clients_keep_the_legacy_immediate_start_protocol() {
    let mut r = room("guess");
    r.wait_for_artwork = false;
    begin(&mut r, 1000);
    assert_eq!(r.phase, "playing");
    assert_eq!(r.deadline, Some(271_000));
}

#[tokio::test]
async fn prepared_jpeg_reuses_source_between_rooms_and_is_smaller_than_png() {
    let root=std::env::temp_dir().join(format!("psq-jpeg-{}",Uuid::new_v4()));
    std::fs::create_dir_all(&root).unwrap();
    let path=root.join("source.png");
    let art=image::RgbImage::from_fn(960,540,|x,y|image::Rgb([(x%255)as u8,(y%255)as u8,((x+y)%255)as u8]));
    art.save(&path).unwrap();
    let png=render_art(&path,0,(0.0,0.0),true).unwrap();
    let start=std::time::Instant::now();
    let (a,b)=tokio::join!(prepared_artwork(path.clone()),prepared_artwork(path.clone()));
    let a=a.unwrap();let b=b.unwrap();
    assert_eq!(a,b);
    assert!(a.len()<png.len());
    let decoded=image::load_from_memory(&a).unwrap();
    assert_eq!((decoded.width(),decoded.height()),(960,540));
    eprintln!("guess source: PNG={} bytes JPEG={} bytes cold preparation={:?}",png.len(),a.len(),start.elapsed());
    std::fs::remove_file(&path).unwrap();
    assert_eq!(prepared_artwork(path.clone()).await.unwrap(),a);
    ART_SOURCES.invalidate(&artwork_cache_key(&path)).await;
    std::fs::remove_dir(root).unwrap();
}

#[test]
fn distinct_clue_stages_share_the_lossless_resized_artwork() {
    let path = std::env::temp_dir().join(format!("guess-decoded-{}.png", Uuid::new_v4()));
    image::RgbImage::from_fn(1280, 720, |x, y| image::Rgb([x as u8, y as u8, (x+y) as u8]))
        .save(&path).unwrap();
    let start = std::time::Instant::now();
    let expected = decode_art_source(&path).unwrap();
    for _ in 1..5 { std::hint::black_box(decode_art_source(&path).unwrap()); }
    let uncached = start.elapsed();
    let start = std::time::Instant::now();
    let first = shared_art_source(&path).unwrap();
    for _ in 1..5 { assert!(Arc::ptr_eq(&first, &shared_art_source(&path).unwrap())); }
    eprintln!("Five source preparations: original {uncached:?}, shared {:?}", start.elapsed());
    assert_eq!(expected.as_bytes(), first.as_bytes());
    image::RgbImage::new(20, 16).save(&path).unwrap();
    assert!(!Arc::ptr_eq(&first, &shared_art_source(&path).unwrap()));
    std::fs::remove_file(path).unwrap();
}
