//! Images and uploads of a chat: transcript images, attachment files and the streamed upload of the HTTP route.

use super::*;

#[derive(Debug, PartialEq, Eq)]
pub(super) enum ImageResult {
    Unchanged,
    Data { mime: String, data: String, mtime: Option<u64> },
}

/// An image from the transcript ("tx:<id>"), or an image file named in a reply, relative to the session folder.
pub(super) async fn image(hub: &Arc<Hub>, src: &str, session: Option<&str>, if_mtime: Option<u64>) -> Result<ImageResult> {
    if let Some(id) = src.strip_prefix("tx:") {
        let g = lock(hub);
        let (mime, data) = session.and_then(|s| g.feeds.get(s)).and_then(|f| f.images.get(id)).cloned().ok_or_else(|| anyhow!("image no longer in memory"))?;
        return Ok(ImageResult::Data { mime, data, mtime: None });
    }
    let cwd = match session {
        Some(s) => window_of(hub, s).await.map(|(_, c)| PathBuf::from(c)),
        None => None,
    };
    image_file(src, &hub.cfg.home, cwd.as_deref(), if_mtime)
}

pub(super) fn image_file(src: &str, home: &Path, cwd: Option<&Path>, if_mtime: Option<u64>) -> Result<ImageResult> {
    let mime = Path::new(src).extension().and_then(|e| attachments::image_mime(&e.to_string_lossy())).ok_or_else(|| anyhow!("not an image file"))?;
    let file = if src.starts_with('/') {
        PathBuf::from(src)
    } else if let Some(r) = src.strip_prefix("~/") {
        home.join(r)
    } else {
        cwd.unwrap_or(home).join(src)
    };
    let meta = std::fs::metadata(&file)?;
    if !meta.is_file() {
        bail!("not an image file"); // a pipe would block the read
    }
    if meta.len() > MAX_IMAGE {
        bail!("image larger than 15 MB");
    }
    let mtime = meta.modified().ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_millis() as u64);
    if let (Some(want), Some(have)) = (if_mtime, mtime) {
        if want == have {
            return Ok(ImageResult::Unchanged);
        }
    }
    Ok(ImageResult::Data { mime: mime.to_string(), data: b64(&std::fs::read(&file)?), mtime })
}

/// Attachments live in the temp folder, never in a project. A file stays for 10 min: the agent reads an image when it is
/// sent, and a text file when the message arrives. A file of a queued message stays until the message goes in.
pub(super) fn attach_dir() -> PathBuf {
    std::env::temp_dir().join("mtty-attach")
}

pub(super) fn sweep_attachments(g: &Inner) {
    let queued: HashSet<String> = g.queues.values().flatten().flat_map(|x| x.get("files").and_then(Value::as_array).cloned().unwrap_or_default()).filter_map(|f| f.as_str().map(str::to_string)).collect();
    for f in crate::util::safe_list(&attach_dir()) {
        let p = attach_dir().join(&f);
        let old = std::fs::metadata(&p).and_then(|m| m.modified()).ok().and_then(|t| t.elapsed().ok()).is_some_and(|d| d > Duration::from_secs(600));
        if old && !queued.contains(&p.display().to_string()) {
            let _ = std::fs::remove_file(&p);
        }
    }
}

pub(super) fn attach_path(name: &str) -> PathBuf {
    let base = name.rsplit('/').next().unwrap_or(name);
    let clean: String = base.chars().map(|c| if c.is_alphanumeric() || c == '_' || c == '.' || c == '-' { c } else { '_' }).collect();
    let r: [u8; 3] = rand::random();
    attach_dir().join(format!("{:02x}{:02x}{:02x}-{clean}", r[0], r[1], r[2]))
}

pub(super) fn upload(hub: &Hub, name: &str, data: &str) -> Result<String> {
    // base64 holds 3 bytes in 4 characters: a longer text decodes to more than the cap, so it is refused before the decode.
    if data.trim().len() > MAX_UPLOAD.div_ceil(3) * 4 {
        bail!("file too large");
    }
    let bytes = base64::engine::general_purpose::STANDARD.decode(data.trim()).map_err(|_| anyhow!("bad base64"))?;
    if bytes.len() > MAX_UPLOAD {
        bail!("file too large");
    }
    std::fs::create_dir_all(attach_dir())?;
    sweep_attachments(&lock(hub));
    let file = attach_path(name);
    std::fs::write(&file, bytes)?;
    Ok(file.display().to_string())
}

/// Streams an HTTP `POST /upload` body directly to the attachment temp folder with O(1) RAM.
pub async fn upload_http(hub: Arc<Hub>, name: &str, body: axum::body::Body) -> axum::response::Response {
    upload_http_with_limit(hub, name, body, MAX_STREAM_UPLOAD).await
}

pub(super) async fn upload_http_with_limit(hub: Arc<Hub>, name: &str, body: axum::body::Body, limit: u64) -> axum::response::Response {
    use axum::http::StatusCode;
    use axum::response::IntoResponse;
    use futures_util::StreamExt;
    use tokio::io::AsyncWriteExt;

    let json_resp = |code: StatusCode, v: Value| (code, [("content-type", "application/json")], v.to_string()).into_response();

    if let Err(e) = tokio::fs::create_dir_all(attach_dir()).await {
        return json_resp(StatusCode::INTERNAL_SERVER_ERROR, json!({ "error": e.to_string() }));
    }
    sweep_attachments(&lock(&hub));
    let file = attach_path(name);
    let mut out = match tokio::fs::File::create(&file).await {
        Ok(f) => f,
        Err(e) => return json_resp(StatusCode::INTERNAL_SERVER_ERROR, json!({ "error": e.to_string() })),
    };
    let mut stream = body.into_data_stream();
    let mut written: u64 = 0;
    while let Some(item) = stream.next().await {
        let chunk = match item {
            Ok(c) => c,
            Err(e) => {
                drop(out);
                let _ = tokio::fs::remove_file(&file).await;
                return json_resp(StatusCode::BAD_REQUEST, json!({ "error": e.to_string() }));
            }
        };
        written = written.saturating_add(chunk.len() as u64);
        if written > limit {
            drop(out);
            let _ = tokio::fs::remove_file(&file).await;
            return json_resp(StatusCode::PAYLOAD_TOO_LARGE, json!({ "error": "file too large" }));
        }
        if let Err(e) = out.write_all(&chunk).await {
            drop(out);
            let _ = tokio::fs::remove_file(&file).await;
            return json_resp(StatusCode::INTERNAL_SERVER_ERROR, json!({ "error": e.to_string() }));
        }
    }
    if let Err(e) = out.flush().await {
        drop(out);
        let _ = tokio::fs::remove_file(&file).await;
        return json_resp(StatusCode::INTERNAL_SERVER_ERROR, json!({ "error": e.to_string() }));
    }
    json_resp(StatusCode::OK, json!({ "path": file.display().to_string() }))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn image_if_mtime_revalidates_relative_session_cwd_path() {
        let root = std::env::temp_dir().join(format!("mttyd-img-mtime-{}", std::process::id()));
        let home = root.join("home");
        let cwd = root.join("session");
        let rel = "shots/pic.png";
        let file = cwd.join(rel);
        std::fs::create_dir_all(&home).unwrap();
        std::fs::create_dir_all(file.parent().unwrap()).unwrap();
        let bytes = b"\x89PNG\r\n\x1a\nfake";
        std::fs::write(&file, bytes).unwrap();

        let first = image_file(rel, &home, Some(&cwd), None).unwrap();
        let mtime = match first {
            ImageResult::Data { mime, data, mtime } => {
                assert_eq!(mime, "image/png");
                assert_eq!(data, b64(bytes));
                mtime.expect("mtime should be present")
            }
            ImageResult::Unchanged => panic!("expected Data on initial fetch"),
        };

        // Matching mtime hits Unchanged.
        assert_eq!(image_file(rel, &home, Some(&cwd), Some(mtime)).unwrap(), ImageResult::Unchanged);

        // Stale mtime returns full payload again.
        let miss = image_file(rel, &home, Some(&cwd), Some(mtime.saturating_sub(1))).unwrap();
        assert_eq!(miss, ImageResult::Data { mime: "image/png".into(), data: b64(bytes), mtime: Some(mtime) });

        let _ = std::fs::remove_dir_all(&root);
    }
}
