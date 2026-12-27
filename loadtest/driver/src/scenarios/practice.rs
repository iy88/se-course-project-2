use super::*;

fn questions(paper: &Value) -> Outcome<&[Value]> {
  paper["questions"]
    .as_array()
    .filter(|q| !q.is_empty())
    .map(Vec::as_slice)
    .ok_or_else(|| "EMPTY_PRACTICE".into())
}

fn check_grade(paper: &Value, choices: &[usize], result: &Value) -> Outcome<Option<usize>> {
  let summary = &result["summary"];
  let graded = questions(result)?;
  let originals = questions(paper)?;
  if originals.len() != choices.len()
    || summary["target"] != paper["target"]
    || summary["total"] != choices.len()
    || result["selections"] != json!(choices)
    || graded.len() != choices.len()
  {
    return Err("PRACTICE_RESULT_MISMATCH".into());
  }
  let mut correct = 0;
  let mut wrong = None;
  for (i, (item, original)) in graded.iter().zip(originals).enumerate() {
    let answer = item["answer"].as_u64().ok_or("MISSING_ANSWER")? as usize;
    if answer >= item["options"].as_array().ok_or("NO_OPTIONS")?.len()
      || ["kind", "stem", "options"]
        .iter()
        .any(|k| item[k] != original[k])
    {
      return Err("PRACTICE_ITEM_MISMATCH".into());
    }
    if choices[i] == answer {
      correct += 1;
    } else {
      wrong.get_or_insert(i);
    }
  }
  if summary["correctCount"] != correct {
    return Err("PRACTICE_GRADE_MISMATCH".into());
  }
  Ok(wrong)
}

impl User {
  // Discover a published section via the same outline and visibility flag as the reader.
  async fn exercise_section(&self, course: &str, metrics: &Metrics) -> Outcome<String> {
    let path = format!("/api/v1/courses/{course}");
    let outline = self
      .get_checked("practice_toc", &format!("{path}/toc"), metrics, Ok)
      .await?;
    let content = id_field(&outline, "contentId")?;
    for chapter in outline["chapters"].as_array().ok_or("NO_CHAPTERS")? {
      for section in chapter["sections"].as_array().ok_or("NO_SECTIONS")? {
        let id = id_field(section, "sectionId")?;
        let url = format!("{path}/sections/{id}?contentId={content}");
        let available = self
          .get_checked("practice_section", &url, metrics, |body| {
            equal_field(&body, "sectionId", id)?;
            body["hasPractice"]
              .as_bool()
              .ok_or_else(|| "MISSING_FIELD:hasPractice".into())
          })
          .await?;
        if available {
          return Ok(id.to_owned());
        }
      }
    }
    Err("NO_SECTION_PRACTICE".into())
  }

  async fn paper(&self, index: u64, metrics: &Metrics) -> Outcome<Value> {
    let course = self.course.as_deref().ok_or("MISSING_SEED_COURSE")?;
    let mut path = format!("/api/v1/courses/{course}/practice");
    let section = if matches!(index % 4, 1 | 2) {
      let id = self.exercise_section(course, metrics).await?;
      path.push_str(&format!("?sectionId={id}"));
      Some(id)
    } else {
      None
    };
    let name = if section.is_some() {
      "section_paper"
    } else {
      "course_paper"
    };
    self
      .get_checked(name, &path, metrics, |paper| {
        let target = &paper["target"];
        equal_field(target, "courseId", course)?;
        id_field(target, "versionId")?;
        if paper["favorite"] != false {
          return Err("UNEXPECTED_PRACTICE_FAVORITE".into());
        }
        if target["sectionId"] != json!(section) {
          return Err("PRACTICE_SECTION_MISMATCH".into());
        }
        for question in questions(&paper)? {
          if question.get("answer").is_some() {
            return Err("PRACTICE_ANSWER_EXPOSED".into());
          }
          if question["options"].as_array().is_none_or(|v| v.len() < 2) {
            return Err("INVALID_PRACTICE_OPTIONS".into());
          }
        }
        Ok(paper)
      })
      .await
  }

  pub(super) async fn practice_qa(
    &self,
    index: u64,
    config: &Workload,
    metrics: &Metrics,
  ) -> Outcome<()> {
    let paper = self.paper(index, metrics).await?;
    let target = &paper["target"];
    let mut origin = json!({"origin":"PRACTICE", "courseId":target["courseId"],
      "practiceVersionId":target["versionId"]});
    if !target["sectionId"].is_null() {
      origin["sectionId"] = target["sectionId"].clone();
    }
    let name = if index % 4 >= 2 {
      origin["questionIndex"] = json!(0);
      "practice_question_qa"
    } else {
      "practice_paper_qa"
    };
    let start = Instant::now();
    let result = self
      .qa(Operation::PracticeQa, &origin, config, metrics)
      .await;
    metrics.record(name, start.elapsed(), &result);
    result
  }

  pub(super) async fn practice(&self, index: u64, metrics: &Metrics) -> Outcome<()> {
    let paper = self.paper(index, metrics).await?;
    let target = &paper["target"];
    let course = id_field(target, "courseId")?;
    let version = id_field(target, "versionId")?;
    let path = format!("/api/v1/courses/{course}");
    let choices = vec![(index % 2) as usize; questions(&paper)?.len()];
    let submit = self
      .session
      .request(Method::POST, &format!("{path}/practice/attempts"))
      .json(&json!({"versionId":version, "selections":choices}));
    let (result, wrong) = self
      .checked("practice_submit", submit, 200, metrics, |body| {
        let wrong = check_grade(&paper, &choices, &body)?;
        Ok((body, wrong))
      })
      .await?;
    let attempt = id_field(&result["summary"], "attemptId")?;
    let record = format!("/api/v1/me/practice-attempts/{attempt}");
    self
      .get_checked("practice_result", &record, metrics, |saved| {
        equal_field(&saved["summary"], "attemptId", attempt)?;
        check_grade(&paper, &choices, &saved)?;
        if saved["questions"] != result["questions"] {
          return Err("PRACTICE_SNAPSHOT_MISMATCH".into());
        }
        Ok(())
      })
      .await?;
    let records = format!("/api/v1/me/practices?courseId={course}&size=1");
    self
      .get_checked("practice_history", &records, metrics, |body| {
        let first = &body["items"][0];
        if ["target", "correctCount", "total"]
          .iter()
          .any(|k| first[k] != result["summary"][k])
        {
          return Err("PRACTICE_HISTORY_MISMATCH".into());
        }
        equal_field(first, "attemptId", attempt)
      })
      .await?;
    self
      .get_checked(
        "practice_recent",
        "/api/v1/me/recent-courses",
        metrics,
        |body| {
          let recent = &body["items"][0];
          equal_field(recent, "courseId", course)?;
          equal_field(&recent["practice"], "attemptId", attempt)?;
          if recent["visitedSectionIds"] != json!([]) || !recent["resumeSection"].is_null() {
            return Err("PRACTICE_MARKED_AS_READING".into());
          }
          Ok(())
        },
      )
      .await?;
    self
      .get_checked(
        "practice_browsing",
        "/api/v1/me/recent-browsing?limit=1",
        metrics,
        |body| {
          let today = &body["items"][0]["items"][0];
          equal_field(today, "courseId", course)?;
          equal_field(&today["practice"], "attemptId", attempt)?;
          if !today["section"].is_null() || !today["material"].is_null() {
            return Err("PRACTICE_MARKED_AS_READING".into());
          }
          Ok(())
        },
      )
      .await?;
    if let Some(i) = wrong {
      self.mistake(&record, &result, i, metrics).await?;
    }
    self.favorites(&path, target, metrics).await
  }

  async fn favorites(&self, path: &str, target: &Value, metrics: &Metrics) -> Outcome<()> {
    let course = id_field(target, "courseId")?;
    let version = id_field(target, "versionId")?;
    for saved in [true, false] {
      for (metric, suffix, payload) in [
        ("course_favorite", "/favorite", json!({"saved":saved})),
        (
          "practice_favorite",
          "/practice/favorite",
          json!({"saved":saved,"sectionId":target["sectionId"]}),
        ),
      ] {
        let put = self
          .session
          .request(Method::PUT, &format!("{path}{suffix}"))
          .json(&payload);
        self
          .checked(metric, put, 200, metrics, |body| {
            if body["saved"] != saved {
              return Err("FAVORITE_WRITE_MISMATCH".into());
            }
            Ok(())
          })
          .await?;
      }
      self
        .get_checked(
          "course_favorite_status",
          &format!("{path}/favorite"),
          metrics,
          |body| {
            if body["saved"] != saved {
              return Err("FAVORITE_READ_MISMATCH".into());
            }
            Ok(())
          },
        )
        .await?;
      self
        .get_checked(
          "favorite_courses",
          "/api/v1/me/favorite-courses",
          metrics,
          |body| {
            if items(&body)?.iter().any(|row| row["courseId"] == course) != saved {
              return Err("COURSE_FAVORITE_MISMATCH".into());
            }
            Ok(())
          },
        )
        .await?;
      let list = format!("/api/v1/me/practices?courseId={course}&favorites=true");
      self
        .get_checked("favorite_practices", &list, metrics, |body| {
          let entry = items(&body)?
            .iter()
            .find(|row| row["target"]["versionId"] == version);
          if entry.is_some() != saved
            || entry.is_some_and(|r| !r["attemptId"].is_null() || !r["correctCount"].is_null())
          {
            return Err("PRACTICE_FAVORITE_MISMATCH".into());
          }
          Ok(())
        })
        .await?;
    }
    Ok(())
  }

  async fn mistake(
    &self,
    record: &str,
    result: &Value,
    i: usize,
    metrics: &Metrics,
  ) -> Outcome<()> {
    let version = id_field(&result["summary"]["target"], "versionId")?;
    let put = self
      .session
      .request(Method::PUT, &format!("{record}/mistakes/{i}"));
    let id = self
      .checked("mistake_add", put, 200, metrics, |body| {
        if body["question"] != result["questions"][i]
          || body["selection"] != result["selections"][i]
          || body["attemptId"] != result["summary"]["attemptId"]
          || body["questionIndex"] != i
        {
          return Err("MISTAKE_SNAPSHOT_MISMATCH".into());
        }
        Ok(id_field(&body, "mistakeId")?.to_owned())
      })
      .await?;
    let list = format!("/api/v1/me/mistakes?versionId={version}");
    self
      .get_checked("mistake_list", &list, metrics, |body| {
        equal_field(&body["items"][0], "mistakeId", &id)
      })
      .await?;
    let remove = self
      .session
      .request(Method::DELETE, &format!("/api/v1/me/mistakes/{id}"));
    self
      .checked("mistake_remove", remove, 200, metrics, |body| {
        equal_field(&body, "mistakeId", &id)
      })
      .await?;
    self
      .get_checked("mistake_removed", &list, metrics, |body| {
        if !items(&body)?.is_empty() {
          return Err("MISTAKE_STILL_PRESENT".into());
        }
        Ok(())
      })
      .await
  }
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn grade_detects_wrong_count_and_changed_snapshot() {
    let item = json!({"kind":"SINGLE", "stem":"A", "options":["a","b"]});
    let paper = json!({"target":{"versionId":"v1"},"questions":[item,item]});
    let mut result = json!({"summary":{"target":paper["target"], "total":2, "correctCount":1},
      "selections":[0,0],"questions":paper["questions"]});
    result["questions"][0]["answer"] = json!(0);
    result["questions"][1]["answer"] = json!(1);
    assert_eq!(check_grade(&paper, &[0, 0], &result), Ok(Some(1)));
    result["summary"]["correctCount"] = json!(2);
    assert_eq!(
      check_grade(&paper, &[0, 0], &result).unwrap_err(),
      "PRACTICE_GRADE_MISMATCH"
    );
    result["questions"][1]["stem"] = json!("B");
    assert_eq!(
      check_grade(&paper, &[0, 0], &result).unwrap_err(),
      "PRACTICE_ITEM_MISMATCH"
    );
  }

  #[test]
  fn origin_distinguishes_paper_and_first_question() {
    let sent =
      json!({"origin":"PRACTICE","courseId":"c","practiceVersionId":"p","questionIndex":0});
    let mut original =
      json!({"type":"PRACTICE","courseId":"c","practiceVersionId":"p","questionIndex":0});
    check_origin(&sent, &original).unwrap();
    for name in ["questionIndex", "practiceVersionId", "courseId"] {
      let mut changed = original.clone();
      changed[name] = Value::Null;
      assert!(check_origin(&sent, &changed).is_err());
    }
    original["sectionId"] = json!("s");
    assert!(check_origin(&sent, &original).is_err());
  }
}
