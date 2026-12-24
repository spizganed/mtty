use super::*;
use std::io::{Read, Write};
use std::os::unix::fs::PermissionsExt;

const KEY: &str = "sk-test-SECRET-abcd";

fn cfg() -> Config {
    let home = crate::settings::common::temp_dir("prov");
    let conf = home.join(".config/mtty");
    std::fs::create_dir_all(&conf).unwrap();
    Config { status: home.join("st"), ptyhost_sock: conf.join("p.sock"), home: home.clone(), conf, port: 1, dir: home, token: "t".into() }
}

/// A server on 127.0.0.1 that answers every request with `status` and `body`. `status` 0: it never answers.
/// Returns its base URL and the requests it got.
fn server(status: u16, body: &'static str) -> (String, std::sync::mpsc::Receiver<String>) {
    let l = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let url = format!("http://{}/v1", l.local_addr().unwrap());
    let (tx, rx) = std::sync::mpsc::channel();
    std::thread::spawn(move || {
        for s in l.incoming() {
            let mut s = s.unwrap();
            let mut got = Vec::new();
            let mut buf = [0u8; 4096];
            loop {
                let n = s.read(&mut buf).unwrap_or(0);
                got.extend_from_slice(&buf[..n]);
                let text = String::from_utf8_lossy(&got).to_lowercase();
                let Some(head) = text.find("\r\n\r\n") else { if n == 0 { break } else { continue } };
                let len = text.lines().find_map(|l| l.strip_prefix("content-length: ")).and_then(|v| v.trim().parse::<usize>().ok()).unwrap_or(0);
                if n == 0 || got.len() >= head + 4 + len {
                    break;
                }
            }
            let _ = tx.send(String::from_utf8_lossy(&got).into_owned());
            if status == 0 {
                std::thread::sleep(Duration::from_secs(3));
                continue;
            }
            let _ = write!(s, "HTTP/1.1 {status} X\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\nLocation: http://127.0.0.1:9/\r\n\r\n{body}", body.len());
        }
    });
    (url, rx)
}

const SHORT: Duration = Duration::from_millis(700);

#[test]
fn the_base_url_is_https_or_a_private_address() {
    for ok in ["https://api.example.com/v1", "http://localhost:11434/v1", "http://127.0.0.1:8080", "http://[fd00::5]/v1", "http://[::1]:5000/v1", "http://nas.local/v1"] {
        assert!(base_url(ok).is_ok(), "{ok}");
    }
    for bad in ["http://api.example.com/v1", "http://8.8.8.8", "http://127.0.0.1@evil.example/v1", "https://a@b.example", "ftp://x", "api.example.com", "http://2130706433", "https://x.example/v1?key=1", "https://", "https://x.example:99999"] {
        assert!(base_url(bad).is_err(), "{bad}");
    }
    assert_eq!(base_url(" https://x.example/v1/chat/completions ").unwrap(), "https://x.example/v1");
    assert_eq!(base_url("https://x.example/v1/").unwrap(), "https://x.example/v1");
}

#[test]
fn models_come_from_the_server_with_the_key() {
    let (url, seen) = server(200, r#"{"data":[{"id":"b"},{"id":"a:8b"},{"id":"bad id"}]}"#);
    assert_eq!(fetch_models(&url, Some(KEY), SHORT).unwrap(), ["a:8b", "b"]);
    let req = seen.recv().unwrap();
    assert!(req.starts_with("GET /v1/models ") && req.to_lowercase().contains(&format!("authorization: bearer {}", KEY.to_lowercase())), "{req}");
}

#[test]
fn each_failure_says_what_is_wrong_and_never_the_key() {
    let say = |status, body| {
        let (url, _seen) = server(status, body);
        let a = fetch_models(&url, Some(KEY), SHORT).unwrap_err().to_string();
        let b = test(&url, Some(KEY), "m", SHORT).unwrap_err().to_string();
        assert!(!a.contains("SECRET") && !b.contains("SECRET"));
        (a, b)
    };
    assert!(say(401, r#"{"error":"bad key sk-test-SECRET-abcd"}"#).0.contains("refused the key"));
    assert!(say(404, "{}").0.contains("Nothing is at this address"));
    assert!(say(404, r#"{"error":{"message":"The model m does not exist"}}"#).1.contains("no model with this name"));
    assert!(say(0, "").0.contains("No answer"));
    let (a, b) = say(200, "<html>sk-test-SECRET-abcd</html>");
    assert!(a.contains("not like an OpenAI-compatible API") && b == a);
    // A redirect is not followed: the key stays at the base URL.
    assert!(say(302, "").0.contains("another address"));
    assert!(fetch_models("http://127.0.0.1:1", None, SHORT).unwrap_err().to_string().contains("No server answers"));
}

#[test]
fn a_test_sends_one_small_chat_request() {
    let (url, seen) = server(200, r#"{"choices":[]}"#);
    test(&url, None, "my-model", SHORT).unwrap();
    let req = seen.recv().unwrap();
    assert!(req.starts_with("POST /v1/chat/completions ") && req.contains(r#""model": "my-model""#) && !req.to_lowercase().contains("authorization"), "{req}");
    let (url, _s) = server(400, r#"{"error":{"message":"max_tokens was reached for this model"}}"#);
    test(&url, None, "m", SHORT).unwrap();
}

#[test]
fn save_writes_the_configs_and_keeps_other_providers_and_the_key_out() {
    let c = cfg();
    let oc = opencode_file(&c);
    std::fs::create_dir_all(oc.parent().unwrap()).unwrap();
    std::fs::write(&oc, r#"{"theme":"x","provider":{"ollama":{"npm":"n"}}}"#).unwrap();
    std::fs::set_permissions(&oc, std::fs::Permissions::from_mode(0o640)).unwrap();
    std::fs::write(c.conf.join("opencode.env"), "OPENCODE_API_KEY=go\n").unwrap();
    let r = request(&c, "provider-save", &json!({ "name": "My Server!", "baseUrl": "https://x.example/v1", "key": KEY, "models": ["a", "b:8b"] }));
    assert_eq!(r["saved"], "my-server", "{r}");
    assert!(!r.to_string().contains("SECRET"));
    assert_eq!(r["list"][0]["last4"], "abcd");
    assert_eq!(r["list"][0]["agents"], json!(["opencode", "pimono", "pi"]));
    let j = crate::util::read_json(&oc);
    assert_eq!(j["theme"], "x");
    assert_eq!(j["provider"]["ollama"]["npm"], "n");
    let p = &j["provider"]["my-server"];
    assert_eq!(p["npm"], "@ai-sdk/openai-compatible");
    assert_eq!(p["options"], json!({ "baseURL": "https://x.example/v1", "apiKey": "{env:MTTY_KEY_MY_SERVER}" }));
    assert_eq!(p["models"]["b:8b"]["name"], "b:8b");
    assert_eq!(std::fs::metadata(&oc).unwrap().permissions().mode() & 0o777, 0o640);
    let env = c.conf.join("opencode.env");
    assert_eq!(std::fs::read_to_string(&env).unwrap(), format!("OPENCODE_API_KEY=go\nMTTY_KEY_MY_SERVER='{KEY}'\n"));
    assert_eq!(std::fs::metadata(&env).unwrap().permissions().mode() & 0o777, 0o600);
    let pi = crate::util::read_json(&keys::pi_dir(&c).join("models.json"));
    assert_eq!(pi["providers"]["my-server"]["apiKey"], "$MTTY_KEY_MY_SERVER");
    let omp = crate::util::read_json(&keys::omp_dir(&c).join("models.yml"));
    assert_eq!(omp["providers"]["my-server"]["apiKey"], "MTTY_KEY_MY_SERVER");
    for f in [oc.clone(), registry_file(&c), keys::pi_dir(&c).join("models.json"), keys::omp_dir(&c).join("models.yml")] {
        assert!(!std::fs::read_to_string(&f).unwrap().contains("SECRET"), "{}", f.display());
    }

    // An edit with no key keeps it; another address needs the key again.
    let edit = |url: &str| request(&c, "provider-save", &json!({ "id": "my-server", "name": "Mine", "baseUrl": url, "models": ["a"] }));
    let r = edit("https://x.example/v1");
    assert!(r.get("error").is_none() && r["list"][0]["keySet"] == true && r["list"][0]["name"] == "Mine", "{r}");
    assert_eq!(edit("https://evil.example/v1")["error"], KEY_AGAIN);
    let r = request(&c, "provider-test", &json!({ "id": "my-server", "baseUrl": "https://evil.example/v1", "model": "a" }));
    assert_eq!(r["text"], KEY_AGAIN);

    let r = request(&c, "provider-remove", &json!({ "id": "my-server" }));
    assert_eq!(r["list"], json!([]));
    assert!(crate::util::read_json(&oc)["provider"].get("my-server").is_none());
    assert_eq!(crate::util::read_json(&oc)["provider"]["ollama"]["npm"], "n");
    assert_eq!(std::fs::read_to_string(&env).unwrap(), "OPENCODE_API_KEY=go\n");
    assert!(crate::util::read_json(&keys::omp_dir(&c).join("models.yml"))["providers"].get("my-server").is_none());
}

#[test]
fn a_settings_file_with_comments_is_not_touched() {
    let c = cfg();
    let oc = opencode_file(&c);
    std::fs::create_dir_all(oc.parent().unwrap()).unwrap();
    let text = "{\n  // mine\n  \"provider\": {}\n}\n";
    std::fs::write(&oc, text).unwrap();
    let r = request(&c, "provider-save", &json!({ "name": "x", "baseUrl": "https://x.example", "key": KEY, "models": ["a"] }));
    assert!(r["error"].as_str().unwrap().contains("did not change it"), "{r}");
    assert_eq!(std::fs::read_to_string(&oc).unwrap(), text);
    assert!(!c.conf.join("opencode.env").exists() && !registry_file(&c).exists());
}

#[test]
fn a_taken_or_built_in_name_gets_a_number_and_real_yaml_stays() {
    let c = cfg();
    let dir = keys::omp_dir(&c);
    std::fs::create_dir_all(&dir).unwrap();
    std::fs::write(dir.join("models.yml"), "providers:\n  mine:\n    baseUrl: u\n").unwrap();
    let r = request(&c, "provider-save", &json!({ "name": "OpenAI", "baseUrl": "http://localhost:1/v1", "models": ["a"] }));
    assert_eq!(r["saved"], "openai-2", "{r}");
    assert_eq!(r["list"][0]["agents"], json!(["opencode", "pimono"]));
    assert_eq!(r["list"][0]["keySet"], false);
    assert_eq!(std::fs::read_to_string(dir.join("models.yml")).unwrap(), "providers:\n  mine:\n    baseUrl: u\n");
    std::fs::write(dir.join("models.yml"), "$schema: https://x\nproviders: {}\n").unwrap();
    let r = request(&c, "provider-save", &json!({ "name": "OpenAI", "baseUrl": "http://localhost:1/v1", "models": ["a"] }));
    assert_eq!(r["saved"], "openai-3", "{r}");
    assert_eq!(crate::util::read_json(&dir.join("models.yml"))["providers"]["openai-3"]["apiKey"], "none");
}
