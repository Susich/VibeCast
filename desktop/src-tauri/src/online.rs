use serde::{Deserialize, Serialize};
use serde_json::Value;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OnlineTrack {
    pub id: String,
    pub title: String,
    pub artist: String,
    pub duration_ms: i64,
    pub source: String,
    pub source_label: String,
    pub format: String,
    pub stream_url: String,
    pub archive_identifier: Option<String>,
    pub is_live: bool,
    pub license: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OnlineSearchResult {
    pub tracks: Vec<OnlineTrack>,
    pub error: Option<String>,
}

const AUDIO_EXTENSIONS: [&str; 5] = ["mp3", "m4a", "ogg", "flac", "wav"];

fn user_agent() -> String {
    format!("VibeCast-Desktop/{}", env!("CARGO_PKG_VERSION"))
}

pub async fn search(client: &reqwest::Client, query: &str, source: &str) -> OnlineSearchResult {
    let trimmed = query.trim();
    if trimmed.is_empty() {
        return OnlineSearchResult {
            tracks: Vec::new(),
            error: None,
        };
    }

    match source {
        "openverse" => single_result(search_openverse(client, trimmed).await),
        "ccmixter" => single_result(search_ccmixter(client, trimmed).await),
        "archive" => single_result(search_archive(client, trimmed).await),
        "radio" => single_result(search_radio(client, trimmed, false).await),
        "radio_ru" => single_result(search_radio(client, trimmed, true).await),
        _ => {
            let (ov, cc, ar, rd) = tokio::join!(
                search_openverse(client, trimmed),
                search_ccmixter(client, trimmed),
                search_archive(client, trimmed),
                search_radio(client, trimmed, false),
            );

            let outcomes = [ov, cc, ar, rd];
            let mut lists: Vec<Vec<OnlineTrack>> = Vec::new();
            let mut errors: Vec<String> = Vec::new();

            for outcome in outcomes {
                match outcome {
                    Ok(items) => {
                        if !items.is_empty() {
                            lists.push(items);
                        }
                    }
                    Err(e) => errors.push(e),
                }
            }

            if errors.len() == 4 && lists.is_empty() {
                let first_err = errors.into_iter().next().unwrap_or_else(|| "Ошибка соединения".to_string());
                return OnlineSearchResult {
                    tracks: Vec::new(),
                    error: Some(format!("Не удалось выполнить поиск: {first_err}")),
                };
            }

            OnlineSearchResult {
                tracks: interleave(lists),
                error: None,
            }
        }
    }
}

fn single_result(res: Result<Vec<OnlineTrack>, String>) -> OnlineSearchResult {
    match res {
        Ok(tracks) => OnlineSearchResult { tracks, error: None },
        Err(err) => OnlineSearchResult {
            tracks: Vec::new(),
            error: Some(format!("Не удалось выполнить поиск: {err}")),
        },
    }
}

fn interleave(lists: Vec<Vec<OnlineTrack>>) -> Vec<OnlineTrack> {
    if lists.is_empty() {
        return Vec::new();
    }
    let max_len = lists.iter().map(|l| l.len()).max().unwrap_or(0);
    let total: usize = lists.iter().map(|l| l.len()).sum();
    let mut out = Vec::with_capacity(total);
    for i in 0..max_len {
        for list in &lists {
            if let Some(item) = list.get(i) {
                out.push(item.clone());
            }
        }
    }
    out
}

async fn get_json(client: &reqwest::Client, url: &str, params: &[(&str, &str)]) -> Result<Value, String> {
    let resp = client
        .get(url)
        .query(params)
        .header("User-Agent", user_agent())
        .header("Accept", "application/json")
        .timeout(std::time::Duration::from_secs(10))
        .send()
        .await
        .map_err(|e| format!("Ошибка сети: {e}"))?;

    if !resp.status().is_success() {
        return Err(format!("Сервер вернул код {}", resp.status().as_u16()));
    }

    resp.json::<Value>()
        .await
        .map_err(|e| format!("Ошибка разбора ответа: {e}"))
}

async fn search_openverse(client: &reqwest::Client, query: &str) -> Result<Vec<OnlineTrack>, String> {
    let json = get_json(
        client,
        "https://api.openverse.org/v1/audio/",
        &[("q", query), ("category", "music"), ("page_size", "20")],
    )
    .await?;

    let results = json
        .get("results")
        .and_then(|v| v.as_array())
        .ok_or_else(|| "Пустой ответ Openverse".to_string())?;

    let mut tracks = Vec::with_capacity(results.len());
    for (idx, item) in results.iter().enumerate() {
        let stream_url = item
            .get("url")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .unwrap_or("");
        if stream_url.is_empty() {
            continue;
        }

        let id = item
            .get("id")
            .and_then(|v| v.as_str())
            .map(str::to_string)
            .unwrap_or_else(|| format!("ov_{idx}"));
        let title = item
            .get("title")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("Без названия")
            .to_string();
        let artist = item
            .get("creator")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("Неизвестный артист")
            .to_string();
        let duration_ms = item.get("duration").and_then(|v| v.as_i64()).unwrap_or(0).max(0);
        let raw_type = item
            .get("filetype")
            .and_then(|v| v.as_str())
            .unwrap_or("mp3")
            .trim()
            .to_lowercase();
        let format = if raw_type.starts_with("mp3") {
            "mp3".to_string()
        } else if AUDIO_EXTENSIONS.contains(&raw_type.as_str()) {
            raw_type
        } else {
            "mp3".to_string()
        };
        let sub_source = item
            .get("source")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .unwrap_or("");
        let source_label = if sub_source.is_empty() {
            "Openverse".to_string()
        } else {
            format!("Openverse · {sub_source}")
        };
        let license = item
            .get("license")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);

        tracks.push(OnlineTrack {
            id: format!("online:openverse:{id}"),
            title,
            artist,
            duration_ms,
            source: "openverse".to_string(),
            source_label,
            format,
            stream_url: stream_url.to_string(),
            archive_identifier: None,
            is_live: false,
            license,
        });
    }

    Ok(tracks)
}

async fn search_ccmixter(client: &reqwest::Client, query: &str) -> Result<Vec<OnlineTrack>, String> {
    let json = get_json(
        client,
        "https://ccmixter.org/api/query",
        &[("f", "json"), ("search", query), ("limit", "15")],
    )
    .await?;

    let items = json
        .as_array()
        .ok_or_else(|| "Некорректный формат ответа ccMixter".to_string())?;

    let mut tracks = Vec::with_capacity(items.len());
    for (idx, item) in items.iter().enumerate() {
        let Some(files) = item.get("files").and_then(|v| v.as_array()) else {
            continue;
        };
        let Some((download_url, format, duration_ms)) = pick_ccmixter_file(files) else {
            continue;
        };

        let id = item
            .get("upload_id")
            .and_then(|v| v.as_str().map(str::to_string).or_else(|| v.as_i64().map(|n| n.to_string())))
            .unwrap_or_else(|| format!("cc_{idx}"));
        let title = item
            .get("upload_name")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("Без названия")
            .to_string();
        let artist = item
            .get("user_real_name")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .or_else(|| {
                item.get("user_name")
                    .and_then(|v| v.as_str())
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
            })
            .unwrap_or("ccMixter Artist")
            .to_string();
        let license = item
            .get("license_name")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);

        tracks.push(OnlineTrack {
            id: format!("online:ccmixter:{id}"),
            title,
            artist,
            duration_ms,
            source: "ccmixter".to_string(),
            source_label: "ccMixter".to_string(),
            format,
            stream_url: download_url,
            archive_identifier: None,
            is_live: false,
            license,
        });
    }

    Ok(tracks)
}

fn pick_ccmixter_file(files: &[Value]) -> Option<(String, String, i64)> {
    let mut fallback: Option<(String, String, i64)> = None;
    for file in files {
        let name = file.get("file_name").and_then(|v| v.as_str()).unwrap_or("");
        let raw_url = file
            .get("download_url")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .unwrap_or("");
        if raw_url.is_empty() {
            continue;
        }
        let ext = name
            .rsplit('.')
            .next()
            .map(|e| e.to_lowercase())
            .filter(|e| AUDIO_EXTENSIONS.contains(&e.as_str()));
        let Some(ext) = ext else {
            continue;
        };

        let secure_url = if let Some(rest) = raw_url.strip_prefix("http://") {
            format!("https://{rest}")
        } else {
            raw_url.to_string()
        };
        let ps = file
            .get("file_format_info")
            .and_then(|v| v.get("ps"))
            .and_then(|v| v.as_str())
            .unwrap_or("");
        let duration_ms = parse_duration_string(ps);

        if ext == "mp3" {
            return Some((secure_url, ext, duration_ms));
        }
        if fallback.is_none() {
            fallback = Some((secure_url, ext, duration_ms));
        }
    }
    fallback
}

fn parse_duration_string(raw: &str) -> i64 {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return 0;
    }
    let parts: Vec<i64> = trimmed
        .split(':')
        .filter_map(|p| p.trim().parse::<i64>().ok())
        .collect();
    match parts.as_slice() {
        [m, s] => (m * 60 + s).max(0) * 1000,
        [h, m, s] => (h * 3600 + m * 60 + s).max(0) * 1000,
        _ => 0,
    }
}

async fn search_archive(client: &reqwest::Client, query: &str) -> Result<Vec<OnlineTrack>, String> {
    let archive_q = format!("mediatype:audio AND ({query})");
    let json = get_json(
        client,
        "https://archive.org/advancedsearch.php",
        &[
            ("q", archive_q.as_str()),
            ("fl[]", "identifier"),
            ("fl[]", "title"),
            ("fl[]", "creator"),
            ("sort[]", "downloads desc"),
            ("rows", "15"),
            ("page", "1"),
            ("output", "json"),
        ],
    )
    .await?;

    let docs = json
        .get("response")
        .and_then(|v| v.get("docs"))
        .and_then(|v| v.as_array())
        .ok_or_else(|| "Пустой ответ Archive.org".to_string())?;

    let mut tracks = Vec::with_capacity(docs.len());
    for doc in docs {
        let identifier = doc
            .get("identifier")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .unwrap_or("");
        if identifier.is_empty() {
            continue;
        }

        let title = extract_json_text(doc.get("title"));
        let artist = extract_json_text(doc.get("creator"));

        tracks.push(OnlineTrack {
            id: format!("online:archive:{identifier}"),
            title: if title.is_empty() { identifier.to_string() } else { title },
            artist: if artist.is_empty() { "Internet Archive".to_string() } else { artist },
            duration_ms: 0,
            source: "archive".to_string(),
            source_label: "Archive.org".to_string(),
            format: "mp3".to_string(),
            stream_url: String::new(),
            archive_identifier: Some(identifier.to_string()),
            is_live: false,
            license: None,
        });
    }

    Ok(tracks)
}

fn extract_json_text(val: Option<&Value>) -> String {
    match val {
        Some(Value::String(s)) => s.trim().to_string(),
        Some(Value::Array(arr)) => arr
            .iter()
            .filter_map(|v| v.as_str().map(str::trim))
            .filter(|s| !s.is_empty())
            .collect::<Vec<_>>()
            .join(", "),
        Some(other) if !other.is_null() => other.to_string().trim().to_string(),
        _ => String::new(),
    }
}

async fn search_radio(
    client: &reqwest::Client,
    query: &str,
    russia_only: bool,
) -> Result<Vec<OnlineTrack>, String> {
    let mut params = vec![
        ("name", query),
        ("limit", "20"),
        ("hidebroken", "true"),
        ("order", "clickcount"),
        ("reverse", "true"),
    ];
    if russia_only {
        params.push(("countrycode", "RU"));
    }

    let json = get_json(
        client,
        "https://de1.api.radio-browser.info/json/stations/search",
        &params,
    )
    .await?;

    let stations = json
        .as_array()
        .ok_or_else(|| "Некорректный формат ответа Radio Browser".to_string())?;

    let mut tracks = Vec::with_capacity(stations.len());
    for (idx, station) in stations.iter().enumerate() {
        let stream_url = station
            .get("url_resolved")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .or_else(|| {
                station
                    .get("url")
                    .and_then(|v| v.as_str())
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
            });
        let Some(stream_url) = stream_url else {
            continue;
        };

        let uuid = station
            .get("stationuuid")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string)
            .unwrap_or_else(|| format!("rb_{idx}"));
        let name = station
            .get("name")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("Онлайн-радио")
            .to_string();
        let country = station
            .get("country")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(if russia_only { "Russia" } else { "Мир" });
        let first_tag = station
            .get("tags")
            .and_then(|v| v.as_str())
            .and_then(|s| s.split(',').next())
            .map(str::trim)
            .filter(|s| !s.is_empty());
        let artist = match first_tag {
            Some(tag) => format!("Онлайн-радио · {country} · {tag}"),
            None => format!("Онлайн-радио · {country}"),
        };
        let codec = station
            .get("codec")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(|s| s.to_lowercase())
            .unwrap_or_else(|| "stream".to_string());
        let bitrate = station.get("bitrate").and_then(|v| v.as_i64()).unwrap_or(0);
        let format = if bitrate > 0 {
            format!("{codec} {bitrate}k")
        } else {
            codec
        };

        tracks.push(OnlineTrack {
            id: format!("online:radio:{uuid}"),
            title: name,
            artist,
            duration_ms: 0,
            source: if russia_only { "radio_ru" } else { "radio" }.to_string(),
            source_label: "Radio Browser".to_string(),
            format,
            stream_url: stream_url.to_string(),
            archive_identifier: None,
            is_live: true,
            license: None,
        });
    }

    Ok(tracks)
}

pub async fn resolve_stream_url(client: &reqwest::Client, track: &OnlineTrack) -> Result<String, String> {
    if !track.stream_url.trim().is_empty() {
        return Ok(track.stream_url.trim().to_string());
    }

    let identifier = track
        .archive_identifier
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .ok_or_else(|| "Отсутствует ссылка на аудиопоток".to_string())?;

    let mut meta_url = url::Url::parse("https://archive.org/metadata/")
        .map_err(|e| format!("Ошибка URL: {e}"))?;
    meta_url
        .path_segments_mut()
        .map_err(|_| "Невозможно построить URL метаданных".to_string())?
        .push(identifier)
        .push("files");

    let json = get_json(client, meta_url.as_str(), &[]).await?;
    let files = json
        .get("result")
        .and_then(|v| v.as_array())
        .ok_or_else(|| "В записи Archive.org нет списка файлов".to_string())?;

    let mut best: Option<(u8, u64, String)> = None;
    for item in files {
        let name = item
            .get("name")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .unwrap_or("");
        if name.is_empty() {
            continue;
        }
        let lower = name.to_lowercase();
        let ext = AUDIO_EXTENSIONS
            .iter()
            .find(|e| lower.ends_with(&format!(".{e}")))
            .copied();
        let Some(ext) = ext else {
            continue;
        };

        let size: u64 = item
            .get("size")
            .and_then(|v| {
                v.as_str()
                    .and_then(|s| s.parse::<u64>().ok())
                    .or_else(|| v.as_u64())
            })
            .unwrap_or(0);

        let priority = match ext {
            "mp3" => {
                if size > 50_000 { 0 } else { 2 }
            }
            "m4a" => 1,
            "ogg" => 3,
            "flac" => 4,
            _ => 5,
        };

        let replace = match &best {
            None => true,
            Some((b_prio, b_size, _)) => priority < *b_prio || (priority == *b_prio && size > *b_size),
        };
        if replace {
            best = Some((priority, size, name.to_string()));
        }
    }

    let (_, _, file_name) = best.ok_or_else(|| "В записи Archive.org нет аудиофайлов".to_string())?;
    let mut download_url = url::Url::parse("https://archive.org/download/")
        .map_err(|e| format!("Ошибка URL: {e}"))?;
    {
        let mut segments = download_url
            .path_segments_mut()
            .map_err(|_| "Невозможно построить URL потока".to_string())?;
        segments.push(identifier);
        for seg in file_name.split('/').filter(|s| !s.is_empty()) {
            segments.push(seg);
        }
    }

    Ok(download_url.to_string())
}
