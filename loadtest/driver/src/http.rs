use std::time::{Duration, Instant};

use reqwest::header::{ACCEPT, CONTENT_TYPE, COOKIE, HeaderMap, HeaderValue, ORIGIN, SET_COOKIE};
use reqwest::{Client, Method, RequestBuilder, Response, Url};
use serde::Deserialize;
use serde_json::{Value, json};

use crate::metrics::{Metrics, Outcome};

const ENTRY: &str = "__Host-p2_entry";
const SESSION: &str = "__Host-p2_session";
const CSRF: &str = "__Host-p2_csrf";

#[derive(Deserialize)]
pub struct Account {
  id: String,
  email: String,
  password: String,
}

impl Account {
  pub fn id(&self) -> &str {
    &self.id
  }

  pub fn is_valid(&self) -> bool {
    is_uuid(self.id()) && !self.email.is_empty() && !self.password.is_empty()
  }
}

#[derive(Clone)]
pub struct Http {
  client: Client,
  base: Url,
  origin: HeaderValue,
  timeout: Duration,
}

pub struct Session {
  http: Http,
  cookies: HeaderValue,
  csrf: HeaderValue,
}

pub struct Reply {
  pub status: u16,
  pub body: Value,
}

impl Reply {
  pub fn expect(self, status: u16) -> Outcome<Value> {
    self.check(status)?;
    Ok(self.body)
  }

  pub fn check(&self, status: u16) -> Outcome<()> {
    if self.status == status {
      return Ok(());
    }
    Err(self.error())
  }

  pub fn error(&self) -> String {
    format!("HTTP_{}:{}", self.status, code(self.body["code"].as_str()))
  }
}

pub fn code(raw: Option<&str>) -> &str {
  raw
    .filter(|value| {
      !value.is_empty()
        && value.len() <= 64
        && value
          .bytes()
          .all(|byte| byte.is_ascii_uppercase() || byte.is_ascii_digit() || byte == b'_')
    })
    .unwrap_or("UNKNOWN")
}

impl Http {
  pub fn new(base: Url, origin: Option<&str>, timeout: Duration) -> anyhow::Result<Self> {
    let default_origin = base.origin().ascii_serialization();
    let origin = origin.unwrap_or(&default_origin);
    let client = Client::builder()
      .redirect(reqwest::redirect::Policy::none())
      .connect_timeout(timeout)
      .pool_idle_timeout(Duration::from_secs(60))
      .no_proxy()
      .build()?;
    Ok(Self {
      client,
      base,
      origin: HeaderValue::from_str(origin)?,
      timeout,
    })
  }

  pub fn request(&self, method: Method, path: &str) -> RequestBuilder {
    let url = self.base.join(path).expect("static path and validated ids");
    self
      .client
      .request(method, url)
      .header(ORIGIN, self.origin.clone())
  }

  pub async fn login(&self, account: &Account, metrics: &Metrics) -> Outcome<Session> {
    let start = Instant::now();
    let result = self.sign_in(account).await;
    metrics.record("account_login", start.elapsed(), &result);
    result
  }

  async fn sign_in(&self, account: &Account) -> Outcome<Session> {
    let entry = self
      .request(Method::GET, "/api/v1/account/entry-context")
      .timeout(self.timeout)
      .send()
      .await
      .map_err(transport)?;
    let entry_cookie = cookie(entry.headers(), ENTRY);
    let body = json_reply(entry).await?.expect(200)?;
    let entry_cookie = entry_cookie?;
    let entry_csrf = secret(field(&body, "csrfToken")?)?;
    let login_request = self
      .request(Method::POST, "/api/v1/account/session")
      .header(COOKIE, secret(&format!("{ENTRY}={entry_cookie}"))?)
      .header("X-CSRF-Token", entry_csrf)
      .json(&json!({ "email": account.email, "password": account.password }))
      .timeout(self.timeout);
    let login = login_request.send().await.map_err(transport)?;
    let session = cookie(login.headers(), SESSION);
    let csrf = cookie(login.headers(), CSRF);
    let identity = json_reply(login).await?.expect(200)?;
    if field(&identity, "accountId")? != account.id {
      return Err("ACCOUNT_MISMATCH".into());
    }
    let session = session?;
    let csrf = csrf?;
    Ok(Session {
      http: self.clone(),
      cookies: secret(&format!("{SESSION}={session}; {CSRF}={csrf}"))?,
      csrf: secret(&csrf)?,
    })
  }
}

impl Session {
  pub fn request(&self, method: Method, path: &str) -> RequestBuilder {
    let write = method != Method::GET && method != Method::HEAD;
    let request = self
      .http
      .request(method, path)
      .header(COOKIE, self.cookies.clone());
    if write {
      request.header("X-CSRF-Token", self.csrf.clone())
    } else {
      request
    }
  }

  pub async fn reply(&self, request: RequestBuilder) -> Outcome<Reply> {
    let response = request
      .timeout(self.http.timeout)
      .send()
      .await
      .map_err(transport)?;
    json_reply(response).await
  }

  pub async fn stream(&self, path: &str, last_event_id: Option<u64>) -> Outcome<Response> {
    let mut request = self
      .request(Method::GET, path)
      .header(ACCEPT, "text/event-stream");
    if let Some(id) = last_event_id {
      request = request.header("Last-Event-ID", id.to_string());
    }
    let response = request.send().await.map_err(transport)?;
    if response.status().as_u16() != 200 {
      return Err(json_reply(response).await?.error());
    }
    let media_type = response
      .headers()
      .get(CONTENT_TYPE)
      .and_then(|value| value.to_str().ok())
      .and_then(|value| value.split(';').next());
    if media_type != Some("text/event-stream") {
      return Err("SSE_CONTENT_TYPE".into());
    }
    Ok(response)
  }
}

async fn json_reply(response: Response) -> Outcome<Reply> {
  let status = response.status().as_u16();
  let body = if status == 204 {
    Value::Null
  } else {
    let bytes = response.bytes().await.map_err(transport)?;
    match serde_json::from_slice(&bytes) {
      Ok(body) => body,
      Err(_) if status >= 400 => Value::Null,
      Err(_) => return Err(format!("INVALID_JSON_HTTP_{status}")),
    }
  };
  Ok(Reply { status, body })
}

pub fn transport(error: reqwest::Error) -> String {
  // The original error may include sensitive request metadata.
  if error.is_timeout() {
    "HTTP_TIMEOUT"
  } else if error.is_connect() {
    "HTTP_CONNECT"
  } else if error.is_body() {
    "HTTP_BODY"
  } else {
    "HTTP_TRANSPORT"
  }
  .into()
}

fn secret(value: &str) -> Outcome<HeaderValue> {
  let mut value = HeaderValue::from_str(value).map_err(|_| "INVALID_TOKEN")?;
  value.set_sensitive(true);
  Ok(value)
}

fn cookie(headers: &HeaderMap, name: &str) -> Outcome<String> {
  let mut values = headers.get_all(SET_COOKIE).iter().filter_map(|header| {
    let (key, value) = header.to_str().ok()?.split(';').next()?.split_once('=')?;
    (key == name && !value.is_empty()).then_some(value)
  });
  let value = values.next().ok_or("MISSING_COOKIE")?;
  if values.next().is_some() {
    return Err("DUPLICATE_COOKIE".into());
  }
  Ok(value.into())
}

pub fn field<'a>(body: &'a Value, key: &str) -> Outcome<&'a str> {
  body[key]
    .as_str()
    .filter(|value| !value.is_empty())
    .ok_or_else(|| format!("MISSING_FIELD:{key}"))
}

pub fn id_field<'a>(body: &'a Value, key: &str) -> Outcome<&'a str> {
  let value = field(body, key)?;
  if !is_uuid(value) {
    return Err(format!("INVALID_UUID_FIELD:{key}"));
  }
  Ok(value)
}

fn is_uuid(value: &str) -> bool {
  value.len() == 36
    && value.bytes().enumerate().all(|(index, byte)| {
      if matches!(index, 8 | 13 | 18 | 23) {
        byte == b'-'
      } else {
        byte.is_ascii_hexdigit()
      }
    })
}

pub fn request_id() -> Outcome<String> {
  let mut bytes = [0_u8; 16];
  getrandom::fill(&mut bytes).map_err(|_| "REQUEST_ID_RANDOM")?;
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  let id = bytes
    .iter()
    .enumerate()
    .fold(String::new(), |mut id, (index, byte)| {
      use std::fmt::Write;
      if matches!(index, 4 | 6 | 8 | 10) {
        id.push('-');
      }
      write!(id, "{byte:02x}").expect("format request identifier");
      id
    });
  Ok(id)
}
