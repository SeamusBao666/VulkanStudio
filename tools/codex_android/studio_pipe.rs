// Android-only, one private model channel per disposable isolated service.
// Preserve the upstream HTTP request serialization and SSE decoder. No
// credentials, addresses, arbitrary headers, or control commands cross it.
use crate::TransportError;
use crate::request::Request;
use crate::transport::StreamResponse;
use bytes::Bytes;
use http::{HeaderMap, HeaderValue, Method, StatusCode};
use std::fs::File;
use std::io::{BufRead, BufReader, Write};
use std::sync::{Mutex, OnceLock};

type Channel = (File, BufReader<File>);
static CHANNEL: OnceLock<Mutex<Option<Channel>>> = OnceLock::new();

pub fn install(write: File, read: File) -> bool {
    CHANNEL.set(Mutex::new(Some((write, BufReader::new(read))))).is_ok()
}

fn rejected() -> TransportError {
    TransportError::Build("Invalid or closed Studio model channel".to_owned())
}

pub(crate) async fn stream(req: Request) -> Result<StreamResponse, TransportError> {
    if req.method != Method::POST || req.url != "https://vicofun.invalid/v1/responses" {
        return Err(rejected());
    }
    let body = req.prepare_wire_body().map_err(TransportError::Build)?
        .body.ok_or_else(rejected)?;
    if !body.starts_with(b"{") || body.contains(&b'\n') || body.contains(&b'\r') {
        return Err(rejected());
    }
    let frames = tokio::task::spawn_blocking(move || exchange(body))
        .await.map_err(|_| rejected())??;
    let mut headers = HeaderMap::new();
    headers.insert(http::header::CONTENT_TYPE, HeaderValue::from_static("text/event-stream"));
    Ok(StreamResponse {
        status: StatusCode::OK,
        headers,
        bytes: Box::pin(futures::stream::iter(frames.into_iter().map(Ok))),
    })
}

// The editor is responsible for authenticated HTTPS and end-of-stream checks.
// Consume the entire transaction before releasing events to the tool loop.
// Never leave the pipe reusable after a truncated or ambiguous exchange.
fn exchange(body: Bytes) -> Result<Vec<Bytes>, TransportError> {
    let mut lock = CHANNEL.get().ok_or_else(rejected)?
        .try_lock().map_err(|_| rejected())?;
    let (mut writer, mut reader) = lock.take().ok_or_else(rejected)?;
    writer.write_all(&body).and_then(|()| writer.write_all(b"\n")).map_err(|_| rejected())?;
    drop(body);
    let mut complete = false;
    let mut frames = Vec::new();
    loop {
        let mut line = String::new();
        reader.read_line(&mut line).map_err(|_| rejected())?;
        if line == "\n" && complete {
            *lock = Some((writer, reader));
            return Ok(frames);
        }
        if complete || !line.ends_with('\n') || line.contains('\r') {
            return Err(rejected());
        }
        let event: serde_json::Value = serde_json::from_str(&line).map_err(|_| rejected())?;
        let name = event["type"].as_str().ok_or_else(rejected)?;
        if !name.starts_with("response.") || !name.bytes().all(|b|
            b.is_ascii_alphanumeric() || b == b'.' || b == b'_') {
            return Err(rejected());
        }
        if matches!(name, "response.failed" | "response.incomplete") {
            return Err(rejected());
        }
        complete = name == "response.completed";
        if complete && event["response"]["status"] != "completed" {
            return Err(rejected());
        }
        frames.push(Bytes::from(format!("event: {name}\ndata: {line}\n")));
    }
}
