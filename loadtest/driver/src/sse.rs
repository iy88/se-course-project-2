use std::collections::VecDeque;
use std::time::{Duration, Instant};

use reqwest::Response;
use serde_json::Value;

use crate::http::{Session, code, transport};
use crate::metrics::{Metrics, Outcome};

const FRAME_LIMIT: usize = 8 * 1024 * 1024;

#[derive(Debug)]
struct Frame {
  event: String,
  id: Option<u64>,
  data: Value,
  received: Instant,
  heartbeat: bool,
}

#[derive(Default)]
struct Parser {
  line: Vec<u8>,
  skip_lf: bool,
  first_line: bool,
  event: String,
  id: Option<u64>,
  data: String,
  heartbeat: bool,
  ready: VecDeque<Frame>,
}

impl Parser {
  fn feed(&mut self, bytes: &[u8], received: Instant) -> Outcome<()> {
    for &byte in bytes {
      if std::mem::take(&mut self.skip_lf) && byte == b'\n' {
        continue;
      }
      match byte {
        b'\r' | b'\n' => {
          self.skip_lf = byte == b'\r';
          self.finish_line(received)?;
        }
        _ => {
          if self.line.len() == FRAME_LIMIT {
            return Err("SSE_LINE_LIMIT".into());
          }
          self.line.push(byte);
        }
      }
    }
    Ok(())
  }

  fn finish_line(&mut self, received: Instant) -> Outcome<()> {
    let raw = std::str::from_utf8(&self.line).map_err(|_| "SSE_INVALID_UTF8")?;
    let line = if self.first_line {
      raw
    } else {
      self.first_line = true;
      raw.strip_prefix('\u{feff}').unwrap_or(raw)
    };
    if line.is_empty() {
      if !self.data.is_empty() {
        self.data.pop();
        let frame = Frame {
          event: std::mem::take(&mut self.event),
          id: self.id.take(),
          data: serde_json::from_str(&self.data).map_err(|_| "SSE_INVALID_JSON")?,
          received,
          heartbeat: false,
        };
        self.ready.push_back(frame);
        self.data.clear();
      } else {
        if self.heartbeat {
          self.ready.push_back(Frame {
            event: String::new(),
            id: None,
            data: Value::Null,
            received,
            heartbeat: true,
          });
        }
        self.event.clear();
        self.id.take();
      }
      self.heartbeat = false;
    } else {
      let (field, value) = line.split_once(':').unwrap_or((line, ""));
      let value = value.strip_prefix(' ').unwrap_or(value);
      match field {
        "" if value == "heartbeat" => self.heartbeat = true,
        "event" => self.event = value.to_owned(),
        "id" => self.id = Some(value.parse().map_err(|_| "SSE_INVALID_ID")?),
        "data" => {
          if self.data.len() + value.len() >= FRAME_LIMIT {
            return Err("SSE_EVENT_LIMIT".into());
          }
          self.data.push_str(value);
          self.data.push('\n');
        }
        _ => {}
      }
    }
    self.line.clear();
    Ok(())
  }
}

struct WireStream {
  response: Response,
  parser: Parser,
}

impl WireStream {
  async fn next(&mut self) -> Outcome<Frame> {
    loop {
      if let Some(frame) = self.parser.ready.pop_front() {
        return Ok(frame);
      }
      let bytes = self
        .response
        .chunk()
        .await
        .map_err(transport)?
        .ok_or("SSE_DISCONNECTED")?;
      self.parser.feed(&bytes, Instant::now())?;
    }
  }
}

pub struct Stream {
  frames: tokio::sync::mpsc::Receiver<Outcome<Frame>>,
  reader: tokio::task::JoinHandle<()>,
}

impl Stream {
  fn start(mut wire: WireStream) -> Self {
    let (sender, frames) = tokio::sync::mpsc::channel(128);
    let reader = tokio::spawn(async move {
      loop {
        let frame = wire.next().await;
        let ended = frame.is_err();
        if sender.send(frame).await.is_err() || ended {
          break;
        }
      }
    });
    Self { frames, reader }
  }

  async fn next(&mut self) -> Outcome<Frame> {
    self
      .frames
      .recv()
      .await
      .ok_or_else(|| "SSE_DISCONNECTED".to_owned())?
  }
}

impl Drop for Stream {
  fn drop(&mut self) {
    self.reader.abort();
  }
}

pub struct Snapshot {
  pub seq: u64,
  body: Value,
}

pub async fn open(
  session: &Session,
  path: &str,
  since: Option<u64>,
  timeout: Duration,
  metrics: &Metrics,
) -> Outcome<(Stream, Snapshot)> {
  let start = Instant::now();
  let result = tokio::time::timeout(timeout, async {
    let mut stream = WireStream {
      response: session.stream(path, since).await?,
      parser: Parser::default(),
    };
    let snapshot = Snapshot::first(stream.next().await?, since)?;
    Ok((Stream::start(stream), snapshot))
  })
  .await
  .unwrap_or_else(|_| Err("SSE_OPEN_TIMEOUT".into()));
  let metric = if since.is_some() {
    "qa_sse_reconnect"
  } else {
    "qa_sse_open"
  };
  metrics.record(metric, start.elapsed(), &result);
  result
}

pub struct Terminal {
  pub result: Outcome<()>,
  pub duration: Duration,
  pub first_content: Option<Duration>,
  pub content: String,
  pub thinking: String,
}

impl Snapshot {
  fn first(frame: Frame, since: Option<u64>) -> Outcome<Self> {
    match frame.event.as_str() {
      "snapshot" => {}
      "subscription_closed" => return Err("SSE_CLOSED_BEFORE_SNAPSHOT".into()),
      "session_deleted" => return Err("SSE_SESSION_DELETED".into()),
      _ if frame.heartbeat => return Err("SSE_HEARTBEAT_BEFORE_SNAPSHOT".into()),
      _ => return Err("SSE_EXPECTED_SNAPSHOT".into()),
    }
    let seq = frame.id.ok_or("SSE_SNAPSHOT_NO_ID")?;
    if since.is_some_and(|old| seq < old)
      || frame.data["throughSeq"]
        .as_str()
        .and_then(|value| value.parse::<u64>().ok())
        != Some(seq)
    {
      return Err("SSE_SNAPSHOT_SEQUENCE".into());
    }
    Ok(Self {
      seq,
      body: frame.data,
    })
  }

  pub fn session_id(&self) -> Option<&str> {
    self.body["sessionId"].as_str()
  }

  fn answer(&self, answer: &str) -> Option<&Value> {
    self.body["messages"]
      .as_array()?
      .iter()
      .find(|message| message["messageId"].as_str() == Some(answer))
  }

  fn answer_text(&self, answer: &str) -> (String, String) {
    let Some(message) = self.answer(answer) else {
      return (String::new(), String::new());
    };
    (
      message["content"].as_str().unwrap_or_default().to_owned(),
      message["thinking"].as_str().unwrap_or_default().to_owned(),
    )
  }

  pub fn recovered_terminal(&self, answer: &str, submitted: Instant) -> Option<Terminal> {
    let message = self.answer(answer)?;
    let (content, thinking) = self.answer_text(answer);
    let result = match message["status"].as_str() {
      Some("COMPLETED") if !content.is_empty() => Ok(()),
      Some("COMPLETED") => Err("QA_EMPTY_COMPLETED_ANSWER".into()),
      Some("FAILED") => Err(format!(
        "QA_FAILED:{}",
        code(message["failureCode"].as_str())
      )),
      _ => return None,
    };
    Some(Terminal {
      result,
      duration: submitted.elapsed(),
      first_content: None,
      content,
      thinking,
    })
  }
}

impl Stream {
  pub async fn hold(
    &mut self,
    duration: Duration,
    required_heartbeats: u64,
    metrics: &Metrics,
  ) -> Outcome<()> {
    let deadline = tokio::time::Instant::now() + duration;
    let mut last = Instant::now();
    let mut heartbeats = 0;
    loop {
      match tokio::time::timeout_at(deadline, self.next()).await {
        Ok(Ok(frame)) if frame.heartbeat => {
          heartbeats += 1;
          metrics.record(
            "qa_sse_heartbeat",
            frame.received.saturating_duration_since(last),
            &Ok(()),
          );
          last = frame.received;
        }
        Ok(Ok(frame))
          if matches!(
            frame.event.as_str(),
            "subscription_closed" | "session_deleted"
          ) =>
        {
          return Err("SSE_IDLE_CLOSED_EARLY".into());
        }
        Ok(Ok(_)) => {}
        Ok(Err(error)) => return Err(error),
        Err(_) if heartbeats >= required_heartbeats => return Ok(()),
        Err(_) => return Err("SSE_MISSING_HEARTBEATS".into()),
      }
    }
  }

  pub async fn terminal(
    &mut self,
    answer: &str,
    snapshot: &mut Snapshot,
    submitted: Instant,
    timeout: Duration,
  ) -> Outcome<Terminal> {
    tokio::time::timeout(timeout.saturating_sub(submitted.elapsed()), async {
      let mut first_content = None;
      let (mut content, mut thinking) = snapshot.answer_text(answer);
      loop {
        let frame = self.next().await?;
        if frame.heartbeat {
          continue;
        }
        if frame.event == "session_deleted" {
          return Err("SSE_SESSION_DELETED".into());
        }
        if frame.event == "subscription_closed" {
          return Err("SSE_CLOSED_BEFORE_TERMINAL".into());
        }
        if frame.event == "snapshot" {
          return Err("SSE_UNEXPECTED_RESNAPSHOT".into());
        }
        let next = frame.id.ok_or("SSE_MISSING_EVENT_ID")?;
        if next <= snapshot.seq {
          return Err("SSE_NONMONOTONIC_ID".into());
        }
        if next != snapshot.seq + 1 {
          return Err("SSE_SEQUENCE_GAP".into());
        }
        snapshot.seq = next;
        if frame.data["answerVersionId"].as_str() != Some(answer) {
          continue;
        }
        let elapsed = frame.received.saturating_duration_since(submitted);
        if frame.event == "delta" {
          let append = frame.data["textAppend"]
            .as_str()
            .ok_or("SSE_INVALID_DELTA")?;
          match frame.data["channel"].as_str() {
            Some("CONTENT") => {
              if !append.is_empty() {
                first_content.get_or_insert(elapsed);
              }
              content.push_str(append);
            }
            Some("THINKING") => thinking.push_str(append),
            _ => return Err("SSE_INVALID_DELTA_CHANNEL".into()),
          }
          if content.len() + thinking.len() > FRAME_LIMIT {
            return Err("SSE_ANSWER_LIMIT".into());
          }
        }
        let result = match frame.event.as_str() {
          "completed" if frame.data["state"].as_str() == Some("COMPLETED") => Ok(()),
          "failed" if frame.data["state"].as_str() == Some("FAILED") => {
            Err(format!("QA_FAILED:{}", code(frame.data["code"].as_str())))
          }
          "completed" | "failed" => return Err("SSE_TERMINAL_STATE_MISMATCH".into()),
          _ => continue,
        };
        return Ok(Terminal {
          result,
          duration: elapsed,
          first_content,
          content,
          thinking,
        });
      }
    })
    .await
    .unwrap_or_else(|_| Err("SSE_TERMINAL_TIMEOUT".into()))
  }
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn first_frame_preserves_close_reason_and_validates_reconnect_cursor() {
    let first = |raw: &str| {
      let mut parser = Parser::default();
      parser.feed(raw.as_bytes(), Instant::now()).unwrap();
      Snapshot::first(parser.ready.pop_front().unwrap(), Some(7)).map(|s| s.seq)
    };
    for (raw, expected) in [
      (
        "event: subscription_closed\ndata: {}\n\n",
        "SSE_CLOSED_BEFORE_SNAPSHOT",
      ),
      (
        "event: session_deleted\ndata: {}\n\n",
        "SSE_SESSION_DELETED",
      ),
      (":heartbeat\n\n", "SSE_HEARTBEAT_BEFORE_SNAPSHOT"),
      ("event: delta\ndata: {}\n\n", "SSE_EXPECTED_SNAPSHOT"),
      (
        "id: 6\nevent: snapshot\ndata: {\"throughSeq\":\"6\"}\n\n",
        "SSE_SNAPSHOT_SEQUENCE",
      ),
      (
        "id: 7\nevent: snapshot\ndata: {\"throughSeq\":\"8\"}\n\n",
        "SSE_SNAPSHOT_SEQUENCE",
      ),
    ] {
      assert_eq!(first(raw), Err(expected.into()));
    }
    assert_eq!(
      first("id: 7\nevent: snapshot\ndata: {\"throughSeq\":\"7\"}\n\n"),
      Ok(7)
    );
  }

  #[test]
  fn parse_stream_across_crlf_and_utf8_boundaries() {
    let mut parser = Parser::default();
    let data =
      "\u{feff}:heartbeat\r\n\r\nid: 12\r\nevent: delta\r\ndata:{\r\ndata: \"x\":\"问答\"}\r\n\r\n";
    for byte in data.as_bytes() {
      parser.feed(&[*byte], Instant::now()).unwrap();
    }
    assert!(parser.ready.pop_front().unwrap().heartbeat);
    let frame = parser.ready.pop_front().unwrap();
    assert_eq!(frame.event, "delta");
    assert_eq!(frame.id, Some(12));
    assert_eq!(frame.data["x"], "问答");
    assert!(parser.ready.is_empty());
  }

  fn fixture(raw: &str) -> (Stream, Instant) {
    let submitted = Instant::now();
    let mut parser = Parser::default();
    parser.feed(raw.as_bytes(), submitted).unwrap();
    let (sender, frames) = tokio::sync::mpsc::channel(16);
    for frame in parser.ready {
      sender.try_send(Ok(frame)).unwrap();
    }
    let reader = tokio::spawn(async move {
      std::future::pending::<()>().await;
      drop(sender);
    });
    (Stream { frames, reader }, submitted)
  }

  #[tokio::test]
  async fn terminal_reassembles_both_channels_after_snapshot_prefix() {
    let (mut stream, submitted) = fixture(concat!(
      "id: 8\nevent: delta\ndata: {\"answerVersionId\":\"a\",\"channel\":\"THINKING\",\"textAppend\":\"B\"}\n\n",
      "id: 9\nevent: delta\ndata: {\"answerVersionId\":\"a\",\"channel\":\"CONTENT\",\"textAppend\":\"热岛\"}\n\n",
      "id: 10\nevent: completed\ndata: {\"answerVersionId\":\"a\",\"state\":\"COMPLETED\"}\n\n",
    ));
    let mut snapshot = Snapshot {
      seq: 7,
      body: serde_json::json!({"messages": [{"messageId":"a", "thinking":"A", "content":"城市"}]}),
    };
    let terminal = stream
      .terminal("a", &mut snapshot, submitted, Duration::from_secs(1))
      .await
      .unwrap();
    assert_eq!(terminal.result, Ok(()));
    assert_eq!(terminal.content, "城市热岛");
    assert_eq!(terminal.thinking, "AB");
    assert!(terminal.first_content.is_some());
  }

  #[tokio::test]
  async fn next_turn_keeps_sequence_but_starts_with_empty_text() {
    let (mut stream, submitted) = fixture(concat!(
      "id: 1\nevent: completed\ndata: {\"answerVersionId\":\"a\",\"state\":\"COMPLETED\"}\n\n",
      "id: 2\nevent: title\ndata: {}\n\n",
      "id: 3\nevent: delta\ndata: {\"answerVersionId\":\"b\",\"channel\":\"CONTENT\",\"textAppend\":\"new\"}\n\n",
      "id: 4\nevent: completed\ndata: {\"answerVersionId\":\"b\",\"state\":\"COMPLETED\"}\n\n",
      "id: 6\nevent: completed\ndata: {\"answerVersionId\":\"c\",\"state\":\"COMPLETED\"}\n\n",
    ));
    let mut snapshot = Snapshot {
      seq: 0,
      body: serde_json::json!({"messages": [{"messageId":"a","content":"old"}]}),
    };
    let timeout = Duration::from_secs(1);
    for (answer, text, seq) in [("a", "old", 1), ("b", "new", 4)] {
      let terminal = stream
        .terminal(answer, &mut snapshot, submitted, timeout)
        .await
        .unwrap();
      assert_eq!(terminal.content, text);
      assert_eq!(snapshot.seq, seq);
    }
    let next = stream
      .terminal("c", &mut snapshot, submitted, timeout)
      .await;
    assert_eq!(next.err().as_deref(), Some("SSE_SEQUENCE_GAP"));
  }

  #[tokio::test]
  async fn missing_sequence_fails_even_when_terminal_is_valid() {
    let (mut stream, submitted) = fixture(
      "id: 9\nevent: completed\ndata: {\"answerVersionId\":\"a\",\"state\":\"COMPLETED\"}\n\n",
    );
    let mut snapshot = Snapshot {
      seq: 7,
      body: Value::Null,
    };
    let error = stream
      .terminal("a", &mut snapshot, submitted, Duration::from_secs(1))
      .await
      .err();
    assert_eq!(error.as_deref(), Some("SSE_SEQUENCE_GAP"));
  }

  #[tokio::test]
  async fn idle_detects_closes_and_missing_heartbeat() {
    let (mut stream, _) = fixture("event: subscription_closed\ndata: {}\n\n");
    let metrics = Metrics::default();
    let result = stream.hold(Duration::from_secs(1), 0, &metrics).await;
    assert_eq!(result, Err("SSE_IDLE_CLOSED_EARLY".into()));
    let (mut stream, _) = fixture("");
    let result = stream.hold(Duration::from_millis(1), 1, &metrics).await;
    assert_eq!(result, Err("SSE_MISSING_HEARTBEATS".into()));
    let (mut stream, _) = fixture(":heartbeat\n\n");
    assert!(
      stream
        .hold(Duration::from_millis(1), 1, &metrics)
        .await
        .is_ok()
    );
  }
}
