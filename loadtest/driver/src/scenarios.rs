mod practice;

use std::time::{Duration, Instant};

use clap::ValueEnum;
use reqwest::{Method, RequestBuilder};
use serde::Serialize;
use serde_json::{Value, json};

use crate::http::{Session, field, id_field, request_id};
use crate::metrics::{Metrics, Outcome};
use crate::sse::{self, Snapshot, Stream, Terminal};

#[derive(Clone, Copy, Debug, Serialize, ValueEnum)]
#[serde(rename_all = "kebab-case")]
pub enum Operation {
  Ordinary,
  Search,
  Browse,
  History,
  Notifications,
  Stats,
  Recommendations,
  CourseNetwork,
  SectionNetwork,
  NodeSearch,
  Practice,
  PracticeQa,
  Qa,
  QaRace,
  QaReconnect,
  #[value(skip)]
  QaFailure,
  #[value(skip)]
  SseIdle,
}

pub const ORDINARY: [Operation; 5] = [
  Operation::Search,
  Operation::Browse,
  Operation::History,
  Operation::Notifications,
  Operation::Stats,
];

pub const SEMANTIC: [Operation; 4] = [
  Operation::Recommendations,
  Operation::CourseNetwork,
  Operation::SectionNetwork,
  Operation::NodeSearch,
];

impl Operation {
  pub fn is_read_or_browse(self) -> bool {
    ORDINARY
      .into_iter()
      .chain(SEMANTIC)
      .any(|op| op.name() == self.name())
  }

  pub fn name(self) -> &'static str {
    match self {
      Self::Ordinary => "ordinary",
      Self::Search => "search",
      Self::Browse => "browse",
      Self::History => "history",
      Self::Notifications => "notifications",
      Self::Recommendations => "recommendations",
      Self::CourseNetwork => "course_network",
      Self::SectionNetwork => "section_network",
      Self::NodeSearch => "node_search",
      Self::Practice => "practice",
      Self::PracticeQa => "practice_qa",
      Self::Stats => "stats",
      Self::Qa => "qa",
      Self::QaRace => "qa_race",
      Self::QaReconnect => "qa_reconnect",
      Self::QaFailure => "qa_failure",
      Self::SseIdle => "sse_idle",
    }
  }

  pub fn needs_course(self) -> bool {
    matches!(
      self,
      Self::Ordinary
        | Self::Search
        | Self::Browse
        | Self::Stats
        | Self::SectionNetwork
        | Self::NodeSearch
        | Self::Practice
        | Self::PracticeQa
    )
  }
}

#[derive(Clone)]
pub struct Workload {
  pub delivery: Option<std::sync::Arc<crate::delivery::DeliveryLog>>,
  pub qa_turns: u32,
  pub keywords: Vec<String>,
  pub qa_timeout: Duration,
  pub http_timeout: Duration,
  pub idle_duration: Duration,
  pub min_heartbeats: u64,
  pub expected_qa_failure_code: Option<String>,
}

pub struct Conversation {
  id: String,
  revision: String,
  tail: Option<String>,
  turns: u32,
  stream: Stream,
  snapshot: Snapshot,
}

pub struct User {
  pub conversation: std::sync::Mutex<Option<Conversation>>,
  pub session: Session,
  pub course: Option<String>,
}

impl User {
  pub async fn run(
    &self,
    operation: Operation,
    index: u64,
    config: &Workload,
    metrics: &Metrics,
  ) -> Outcome<()> {
    let start = Instant::now();
    let result = match operation {
      Operation::Ordinary => unreachable!("ordinary operation already resolved"),
      Operation::Search => self
        .search(config.keyword(index), metrics)
        .await
        .map(|_| ()),
      Operation::Browse => self.browse(metrics).await,
      Operation::History => self.history(metrics).await,
      Operation::Notifications => self.notifications(metrics).await,
      Operation::Recommendations => {
        self
          .get_checked(
            "recommendation_list",
            "/api/v1/me/recommendations?limit=4",
            metrics,
            |body| crate::semantic::recommendations(&body, self.course.as_deref()),
          )
          .await
      }
      Operation::CourseNetwork => {
        self
          .get_checked(
            "global_graph",
            "/api/v1/semantic-network?mode=COURSE",
            metrics,
            |body| crate::semantic::graph(&body, None),
          )
          .await
      }
      Operation::SectionNetwork => self.section_network(metrics).await,
      Operation::NodeSearch => {
        let keyword = config.keyword(index);
        let request = self
          .session
          .request(Method::GET, "/api/v1/semantic-network/nodes")
          .query(&[("q", keyword)]);
        self
          .checked("network_nodes", request, 200, metrics, |body| {
            crate::semantic::search(items(&body)?, keyword)
          })
          .await
      }
      Operation::Stats => self.stats(metrics).await,
      Operation::Practice => self.practice(config.practice_variant(index), metrics).await,
      Operation::PracticeQa => {
        self
          .practice_qa(config.practice_variant(index), config, metrics)
          .await
      }
      Operation::SseIdle => self.sse_idle(config, metrics).await,
      Operation::Qa | Operation::QaRace | Operation::QaReconnect | Operation::QaFailure => {
        self
          .qa(operation, &json!({"origin":"DIRECT"}), config, metrics)
          .await
      }
    };
    metrics.record(operation.name(), start.elapsed(), &result);
    result
  }

  pub async fn search(&self, keyword: &str, metrics: &Metrics) -> Outcome<String> {
    let request = self
      .session
      .request(Method::GET, "/api/v1/courses")
      .query(&[("keyword", keyword), ("size", "10")]);
    self
      .checked("course_search", request, 200, metrics, |data| {
        course_for_title(&data, keyword)
      })
      .await
  }

  async fn section_network(&self, metrics: &Metrics) -> Outcome<()> {
    let course = self.course.as_deref().ok_or("MISSING_SEED_COURSE")?;
    self
      .get_checked(
        "local_graph",
        &format!("/api/v1/courses/{course}/semantic-network?includeCrossCourse=false"),
        metrics,
        |body| crate::semantic::graph(&body, Some(course)),
      )
      .await
  }

  async fn browse(&self, metrics: &Metrics) -> Outcome<()> {
    let course = self.course.as_deref().ok_or("MISSING_SEED_COURSE")?;
    let detail_path = format!("/api/v1/courses/{course}");
    let detail = self
      .get_checked("course_detail", &detail_path, metrics, |body| {
        equal_field(&body, "courseId", course)?;
        Ok(id_field(&body, "contentId")?.to_owned())
      })
      .await?;
    let toc = self
      .get_checked(
        "course_toc",
        &format!("{detail_path}/toc"),
        metrics,
        |body| {
          equal_field(&body, "courseId", course)?;
          equal_field(&body, "contentId", &detail)?;
          let section = body["chapters"]
            .as_array()
            .ok_or("MISSING_FIELD:chapters")?
            .iter()
            .filter_map(|chapter| chapter["sections"].as_array())
            .flatten()
            .next()
            .ok_or("NO_COURSE_SECTION")?;
          Ok(id_field(section, "sectionId")?.to_owned())
        },
      )
      .await?;
    let section = self
      .session
      .request(Method::GET, &format!("{detail_path}/sections/{toc}"))
      .query(&[("contentId", detail.as_str())]);
    self
      .checked("section_body", section, 200, metrics, |body| {
        equal_field(&body, "courseId", course)?;
        equal_field(&body, "contentId", &detail)?;
        equal_field(&body, "sectionId", &toc)?;
        if !body["bodyMarkdown"].is_string() {
          return Err("MISSING_FIELD:bodyMarkdown".into());
        }
        Ok(())
      })
      .await?;
    let visit = self
      .session
      .request(Method::POST, "/api/v1/learning/visits")
      .json(&json!({
          "visitId": request_id()?,
          "courseId": course,
          "contentId": detail,
          "sectionId": toc,
      }));
    self
      .checked("learning_visit", visit, 204, metrics, |_| Ok(()))
      .await
  }

  async fn history(&self, metrics: &Metrics) -> Outcome<()> {
    let first = self
      .get_checked(
        "qa_history_list",
        "/api/v1/qa/sessions?size=10",
        metrics,
        |body| {
          items(&body)?
            .first()
            .map(|item| id_field(item, "sessionId").map(str::to_owned))
            .transpose()
        },
      )
      .await?;
    if let Some(session) = first {
      self
        .get_checked(
          "qa_history_detail",
          &format!("/api/v1/qa/sessions/{session}"),
          metrics,
          |body| equal_field(&body, "sessionId", &session),
        )
        .await?;
    }
    Ok(())
  }

  async fn notifications(&self, metrics: &Metrics) -> Outcome<()> {
    self
      .get_checked(
        "notifications_list",
        "/api/v1/notifications?size=10",
        metrics,
        |body| items(&body).map(|_| ()),
      )
      .await?;
    self
      .get_checked(
        "notifications_unread",
        "/api/v1/notifications/unread-count",
        metrics,
        |body| nonnegative(&body, "unreadCount"),
      )
      .await
  }

  async fn stats(&self, metrics: &Metrics) -> Outcome<()> {
    let course = self.course.as_deref().ok_or("MISSING_SEED_COURSE")?;
    for (metric, path) in [
      ("recent_courses", "/api/v1/me/recent-courses"),
      ("recent_browsing", "/api/v1/me/recent-browsing"),
    ] {
      self
        .get_checked(metric, path, metrics, |body| items(&body).map(|_| ()))
        .await?;
    }
    self
      .get_checked(
        "course_visit_count",
        &format!("/api/v1/courses/{course}/visit-count"),
        metrics,
        |body| {
          equal_field(&body, "objectId", course)?;
          nonnegative(&body, "studentVisits")
        },
      )
      .await
  }

  async fn create_session(&self, origin: &Value, metrics: &Metrics) -> Outcome<(String, String)> {
    let create = self
      .session
      .request(Method::POST, "/api/v1/qa/sessions")
      .json(origin);
    self
      .checked("qa_session_create", create, 201, metrics, |body| {
        check_origin(origin, &body["origin"])?;
        Ok((
          id_field(&body, "sessionId")?.to_owned(),
          field(&body, "historyRevision")?.to_owned(),
        ))
      })
      .await
  }

  async fn sse_idle(&self, config: &Workload, metrics: &Metrics) -> Outcome<()> {
    let (id, _) = self
      .create_session(&json!({"origin":"DIRECT"}), metrics)
      .await?;
    let path = format!("/api/v1/qa/sessions/{id}/events");
    let (mut stream, snapshot) =
      sse::open(&self.session, &path, None, config.http_timeout, metrics).await?;
    if snapshot.session_id() != Some(id.as_str()) {
      return Err("SSE_SESSION_MISMATCH".into());
    }
    stream
      .hold(config.idle_duration, config.min_heartbeats, metrics)
      .await
  }

  async fn qa(
    &self,
    operation: Operation,
    origin: &Value,
    config: &Workload,
    metrics: &Metrics,
  ) -> Outcome<()> {
    // Each virtual user has one in-flight operation. Discard state on any failure.
    let cached = self.conversation.lock().unwrap().take();
    let Conversation {
      id,
      revision,
      tail,
      turns,
      stream,
      snapshot: initial,
    } = match cached {
      Some(active) => active,
      None => {
        let (id, revision) = self.create_session(origin, metrics).await?;
        let events = format!("/api/v1/qa/sessions/{id}/events");
        let (stream, snapshot) =
          sse::open(&self.session, &events, None, config.http_timeout, metrics).await?;
        if snapshot.session_id() != Some(id.as_str()) {
          return Err("SSE_SESSION_MISMATCH".into());
        }
        Conversation {
          id,
          revision,
          tail: None,
          turns: 0,
          stream,
          snapshot,
        }
      }
    };
    let path = format!("/api/v1/qa/sessions/{id}");
    let reconnect = matches!(operation, Operation::QaReconnect);
    let mut stream = Some(stream);
    if reconnect {
      stream.take();
    }
    let request_id = request_id()?;
    let prompt = if matches!(operation, Operation::QaFailure) {
      include_str!("../../resources/prompts/failure.txt").trim()
    } else if matches!(operation, Operation::PracticeQa) {
      include_str!("../../resources/prompts/practice.txt").trim()
    } else {
      include_str!("../../resources/prompts/question.txt").trim()
    };
    let mut body = json!({
        "requestId": request_id,
        "operation": "ASK",
        "text": prompt,
        "base": {"tailAnswerVersionId": tail, "historyRevision": revision}
    });
    let generate = format!("{path}/generations");
    let submitted = Instant::now();
    let answer = if matches!(operation, Operation::QaRace) {
      self
        .race(&generate, &mut body, &request_id, metrics)
        .await?
    } else {
      self.accept(&generate, &body, &request_id, metrics).await?
    };
    let (mut stream, mut snapshot) = match stream {
      Some(stream) => (stream, initial),
      None => {
        sse::open(
          &self.session,
          &format!("{path}/events"),
          Some(initial.seq),
          config.http_timeout,
          metrics,
        )
        .await?
      }
    };
    if snapshot.session_id() != Some(id.as_str()) {
      return Err("SSE_SESSION_MISMATCH".into());
    }
    let terminal = Self::qa_terminal(
      &mut stream,
      &mut snapshot,
      &answer,
      submitted,
      config,
      operation,
      metrics,
    )
    .await?;
    let revision = self
      .get_checked("qa_terminal_history", &path, metrics, |body| {
        equal_field(&body, "sessionId", &id)?;
        check_origin(origin, &body["origin"])?;
        let messages = body["messages"]
          .as_array()
          .ok_or("MISSING_FIELD:messages")?;
        let expected_status = if matches!(operation, Operation::QaFailure) {
          "FAILED"
        } else {
          "COMPLETED"
        };
        let answers = messages
          .iter()
          .filter(|message| message["role"] == "ASSISTANT")
          .collect::<Vec<_>>();
        if answers.len() != turns as usize + 1 {
          return Err("QA_ANSWER_COUNT_MISMATCH".into());
        }
        let response = answers[turns as usize];
        equal_field(response, "messageId", &answer)?;
        equal_field(response, "status", expected_status)?;
        if expected_status == "COMPLETED" {
          let content = field(response, "content")?;
          if terminal.content != content {
            return Err("SSE_READBACK_CONTENT_MISMATCH".into());
          }
          if terminal.thinking != response["thinking"].as_str().unwrap_or_default() {
            return Err("SSE_READBACK_THINKING_MISMATCH".into());
          }
        } else if field(response, "failureCode")?
          != config
            .expected_qa_failure_code
            .as_deref()
            .unwrap_or_default()
        {
          return Err("SSE_READBACK_FAILURE_MISMATCH".into());
        }
        if matches!(operation, Operation::Qa | Operation::PracticeQa) {
          equal_field(&body, "tailAnswerVersionId", &answer)?;
        }
        Ok(field(&body, "historyRevision")?.to_owned())
      })
      .await?;
    if matches!(operation, Operation::Qa) && turns + 1 < config.qa_turns {
      *self.conversation.lock().unwrap() = Some(Conversation {
        id,
        revision,
        tail: Some(answer),
        turns: turns + 1,
        stream,
        snapshot,
      });
    }
    Ok(())
  }

  async fn race(
    &self,
    path: &str,
    body: &mut Value,
    id: &str,
    metrics: &Metrics,
  ) -> Outcome<String> {
    let (left, right) = tokio::join!(
      self.accept(path, body, id, metrics),
      self.accept(path, body, id, metrics),
    );
    let answer = left?;
    if answer != right? {
      return Err("QA_RACE_DIFFERENT_ANSWERS".into());
    }
    body["text"] = include_str!("../../resources/prompts/conflict.txt")
      .trim()
      .into();
    let request = self.session.request(Method::POST, path).json(body);
    self
      .checked("qa_request_id_conflict", request, 409, metrics, |data| {
        equal_field(&data, "code", "REQUEST_ID_REUSED")
      })
      .await?;
    Ok(answer)
  }

  async fn accept(&self, path: &str, body: &Value, id: &str, metrics: &Metrics) -> Outcome<String> {
    let request = self.session.request(Method::POST, path).json(body);
    self
      .checked("qa_generation_accepted", request, 202, metrics, |data| {
        equal_field(&data, "requestId", id)?;
        Ok(id_field(&data, "answerVersionId")?.to_owned())
      })
      .await
  }

  async fn qa_terminal(
    stream: &mut Stream,
    snapshot: &mut Snapshot,
    answer: &str,
    submitted: Instant,
    config: &Workload,
    operation: Operation,
    metrics: &Metrics,
  ) -> Outcome<Terminal> {
    let reconnect = matches!(operation, Operation::QaReconnect);
    let terminal = if reconnect {
      snapshot.recovered_terminal(answer, submitted)
    } else {
      None
    };
    let result = match terminal {
      Some(terminal) => {
        metrics.record(
          "qa_terminal_recovered_from_snapshot",
          terminal.duration,
          &terminal.result,
        );
        Ok(terminal)
      }
      None => {
        stream
          .terminal(answer, snapshot, submitted, config.qa_timeout)
          .await
      }
    };
    let mut terminal = match result {
      Ok(terminal) => terminal,
      Err(error) => {
        let result = Err(error);
        metrics.record("qa_terminal", submitted.elapsed(), &result);
        return result;
      }
    };
    let result = std::mem::replace(&mut terminal.result, Ok(()));
    let result = if matches!(operation, Operation::QaFailure) {
      match (result, config.expected_qa_failure_code.as_deref()) {
        (Err(actual), Some(expected)) if actual == format!("QA_FAILED:{expected}") => Ok(()),
        (Err(actual), _) => Err(actual),
        (Ok(()), _) => Err("QA_UNEXPECTED_COMPLETION".into()),
      }
    } else {
      result
    };
    metrics.record("qa_terminal", terminal.duration, &result);
    if let Some(log) = &config.delivery
      && result.is_ok()
      && let Some(first) = terminal.first_content
    {
      log.record(answer, submitted, first, terminal.duration);
    }
    if let Some(elapsed) = terminal.first_content {
      metrics.record("qa_first_content", elapsed, &Ok(()));
    } else if result.is_ok() && !reconnect && !matches!(operation, Operation::QaFailure) {
      metrics.record(
        "qa_first_content",
        terminal.duration,
        &Err::<(), _>("SSE_MISSING_CONTENT_DELTA".into()),
      );
    }
    result.map(|()| terminal)
  }

  async fn get_checked<T>(
    &self,
    name: &'static str,
    path: &str,
    metrics: &Metrics,
    check: impl FnOnce(Value) -> Outcome<T>,
  ) -> Outcome<T> {
    self
      .checked(
        name,
        self.session.request(Method::GET, path),
        200,
        metrics,
        check,
      )
      .await
  }

  async fn checked<T>(
    &self,
    name: &'static str,
    request: RequestBuilder,
    status: u16,
    metrics: &Metrics,
    check: impl FnOnce(Value) -> Outcome<T>,
  ) -> Outcome<T> {
    let start = Instant::now();
    let result = self
      .session
      .reply(request)
      .await
      .and_then(|reply| reply.expect(status))
      .and_then(check);
    metrics.record(name, start.elapsed(), &result);
    result
  }
}

impl Workload {
  // Rotate paper and question choices when user counts are multiples of the course count.
  fn practice_variant(&self, index: u64) -> u64 {
    (index + index / self.keywords.len() as u64) % 4
  }

  pub fn keyword(&self, index: u64) -> &str {
    &self.keywords[(index % self.keywords.len() as u64) as usize]
  }
}

fn check_origin(sent: &Value, received: &Value) -> Outcome<()> {
  if received["type"] != sent["origin"]
    || [
      "courseId",
      "sectionId",
      "materialVersionId",
      "practiceVersionId",
      "questionIndex",
    ]
    .iter()
    .any(|key| received[key] != sent[key])
  {
    return Err("QA_ORIGIN_MISMATCH".into());
  }
  Ok(())
}

fn course_for_title(data: &Value, title: &str) -> Outcome<String> {
  let course = items(data)?
    .iter()
    .find(|course| course["name"] == title)
    .ok_or("MISSING_SEED_COURSE_IN_RESULTS")?;
  Ok(id_field(course, "courseId")?.to_owned())
}

fn items(body: &Value) -> Outcome<&[Value]> {
  body["items"]
    .as_array()
    .map(Vec::as_slice)
    .ok_or_else(|| "MISSING_FIELD:items".to_owned())
}

fn equal_field(body: &Value, key: &str, expected: &str) -> Outcome<()> {
  if field(body, key)? != expected {
    return Err(format!("UNEXPECTED_FIELD:{key}"));
  }
  Ok(())
}

fn nonnegative(body: &Value, key: &str) -> Outcome<()> {
  body[key]
    .as_u64()
    .map(|_| ())
    .ok_or_else(|| format!("INVALID_COUNT:{key}"))
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn select_the_requested_course_even_when_another_course_ranks_first() {
    let id = "d4fa12af-bc6c-4161-bc28-cf8f307c9056";
    let data = json!({"items":[
      {"name":"软件工程导论","courseId":"fb652ea5-608c-4654-8120-6fd0630e7214"},
      {"name":"软件工程","courseId":id}
    ]});
    assert_eq!(course_for_title(&data, "软件工程"), Ok(id.into()));
    assert_eq!(
      course_for_title(&data, "软件"),
      Err("MISSING_SEED_COURSE_IN_RESULTS".into())
    );
  }
}
