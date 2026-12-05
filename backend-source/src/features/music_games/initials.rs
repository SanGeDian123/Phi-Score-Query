use pinyin::ToPinyin;

use crate::features::song::models::SongInfo;

fn is_han(ch: char) -> bool {
    matches!(ch, '\u{3400}'..='\u{9fff}' | '\u{f900}'..='\u{faff}' | '\u{20000}'..='\u{323af}')
}

fn hiragana(ch: char) -> char {
    if matches!(ch, 'ァ'..='ヶ') {
        char::from_u32(ch as u32 - 0x60).unwrap_or(ch)
    } else {
        ch
    }
}

fn kana_initial(ch: char) -> Option<char> {
    [
        ('a', "あぁ"), ('i', "いぃ"), ('u', "うぅ"), ('e', "えぇ"), ('o', "おぉを"),
        ('k', "かきくけこゕゖ"), ('g', "がぎぐげご"), ('s', "さしすせそ"),
        ('z', "ざずぜぞ"), ('j', "じぢ"), ('t', "たつてと"), ('c', "ち"),
        ('d', "だでど"), ('n', "なにぬねのん"), ('h', "はひへほ"), ('f', "ふ"),
        ('b', "ばびぶべぼ"), ('p', "ぱぴぷぺぽ"), ('m', "まみむめも"),
        ('y', "やゆよゃゅょ"), ('r', "らりるれろ"), ('w', "わゎゐゑ"),
        ('v', "ゔ"),
    ]
    .into_iter()
    .find_map(|(initial, kana)| kana.contains(ch).then_some(initial))
    .or_else(|| (ch == 'づ').then_some('z'))
}

// Han initials in reading order, keyed by title. Japanese readings and Chinese
// polyphones require the song's context rather than a character dictionary.
fn title_reading(title: &str) -> Option<&'static str> {
    Some(match title {
        "重生" => "cs",
        "双重间谍 (Double Agent)" => "scjd",
        "尊師 ～The Guru～" => "ss",
        "望影の方舟Six" => "mkhb",
        "萤火虫の怨" => "yhcy",
        "狂喜蘭舞" => "kkrb",
        "雪降り、メリクリ" => "yf",
        "大和撫子 -Wild Dances-" => "ymns",
        "桜樹街道" => "sgkd", // Sakuragi Kaidō.
        "いざ、参ります" => "m",
        "月詠に鳴る" => "tyn",
        "祈 -我ら神祖と共に歩む者なり-" => "iwsstam",
        "聖夜讃歌" => "sysk",
        "幽世桔梗" => "kykk",
        "千紫万紅" => "ssbk",
        "明鏡烈火" => "mkrk",
        "白と黒のバケモノ" => "sk",
        "宇宙残骸少女 (Cosmic Dusty Girl)" => "uczgsj",
        "雪降り ~雪が降っている~" => "yfyf",
        "最高傑作" => "skks",
        "彼方へ、名もなき海辺より" => "knnub",
        "玩具狂奏曲 -終焉-" => "ggkskse",
        "夢の降る日に" => "yfh",
        "Lyrith -迷宮リリス-" => "mk",
        "心の記憶" => "kko",
        _ => return None,
    })
}

pub(super) fn initials(song: &SongInfo) -> Vec<Option<char>> {
    let title = song.name.trim();
    if matches!(title, "彩" | "光") {
        return vec![None; song.name.chars().count()];
    }
    let mut reading = title_reading(title).unwrap_or_default().chars();
    let chars: Vec<_> = song.name.chars().map(hiragana).collect();
    let mut initials = Vec::with_capacity(chars.len());
    for (index, &ch) in chars.iter().enumerate() {
        let initial = match ch {
            'へ' if title == "彼方へ、名もなき海辺より" => Some('e'),
            'っ' => chars.get(index + 1).copied().and_then(kana_initial).map(|next| {
                // Hepburn writes a doubled ch with t (e.g. matcha).
                if next == 'c' { 't' } else { next }
            }),
            'ぁ' | 'ぃ' | 'ぅ' | 'ぇ' | 'ぉ' | 'ゃ' | 'ゅ' | 'ょ' => {
                initials.last().copied().flatten().or_else(|| kana_initial(ch))
            }
            'ゝ' | 'ゞ' => initials.last().copied().flatten(),
            _ if is_han(ch) => reading.next().or_else(|| ch.to_pinyin()?.plain().chars().next()),
            _ => kana_initial(ch),
        };
        initials.push(initial);
    }
    initials
}
