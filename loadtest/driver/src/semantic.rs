use std::collections::HashSet;

use serde_json::Value;

use crate::http::{field, id_field};
use crate::metrics::Outcome;

pub fn recommendations(body: &Value, visited: Option<&str>) -> Outcome<()> {
  let items = body["items"].as_array().ok_or("MISSING_FIELD:items")?;
  match field(body, "recommendationAvailability")? {
    "EMPTY" if items.is_empty() => return Ok(()),
    "READY" if !items.is_empty() => (),
    "UPDATING" => (),
    _ => return Err("INVALID_RECOMMENDATION_STATE".into()),
  }
  if items.len() > 4 {
    return Err("RECOMMENDATION_LIMIT".into());
  }
  let mut seen = HashSet::new();
  let mut previous = 0;
  for item in items {
    let course = id_field(item, "courseId")?;
    let rank = item["rank"].as_u64().ok_or("INVALID_RANK")?;
    if Some(course) == visited || !seen.insert(course) || rank <= previous {
      return Err("INVALID_RECOMMENDATION".into());
    }
    previous = rank;
  }
  Ok(())
}

pub fn graph(body: &Value, course: Option<&str>) -> Outcome<()> {
  id_field(body, "projectionId")?;
  let nodes = body["nodes"].as_array().ok_or("MISSING_FIELD:nodes")?;
  let edges = body["edges"].as_array().ok_or("MISSING_FIELD:edges")?;
  if nodes.is_empty() || !matches!(field(body, "networkAvailability")?, "READY" | "UPDATING") {
    return Err("NETWORK_NOT_READY".into());
  }
  let mut keys = HashSet::new();
  let mut section = false;
  for node in nodes {
    let id = id_field(node, "courseId")?;
    let kind = field(node, "nodeType")?;
    if course.is_some_and(|expected| expected != id) || !keys.insert(field(node, "nodeKey")?) {
      return Err("INVALID_NETWORK_NODE".into());
    }
    match kind {
      "COURSE" => (),
      "SECTION" if course.is_some() => {
        id_field(node, "sectionId")?;
        section = true;
      }
      _ => return Err("INVALID_NODE_TYPE".into()),
    }
  }
  if course.is_some() && !section {
    return Err("NO_SECTION_NODE".into());
  }
  for edge in edges {
    if !keys.contains(field(edge, "source")?) || !keys.contains(field(edge, "target")?) {
      return Err("DANGLING_EDGE".into());
    }
  }
  Ok(())
}

pub fn search(items: &[Value], keyword: &str) -> Outcome<()> {
  if items.is_empty() {
    return Err("NO_SEMANTIC_RESULT".into());
  }
  for node in items {
    id_field(node, "courseId")?;
    if !field(node, "title")?.contains(keyword) {
      return Err("UNEXPECTED_NODE_TITLE".into());
    }
  }
  Ok(())
}

#[cfg(test)]
mod tests {
  use super::*;
  use serde_json::json;

  const A: &str = "a0000000-0000-4000-8000-000000000001";
  const B: &str = "b0000000-0000-4000-8000-000000000002";

  #[test]
  fn cold_start_and_pending_are_valid_but_ready_requires_items() {
    let mut body = json!({"recommendationAvailability":"EMPTY","items":[]});
    recommendations(&body, None).unwrap();
    body["recommendationAvailability"] = json!("UPDATING");
    recommendations(&body, None).unwrap();
    body["recommendationAvailability"] = json!("READY");
    assert!(recommendations(&body, None).is_err());
  }

  #[test]
  fn recommendations_allow_rank_gaps_but_exclude_repeats_and_visits() {
    let mut body = json!({"recommendationAvailability":"READY","items":[
      {"courseId":A,"rank":1},{"courseId":B,"rank":3}
    ]});
    recommendations(&body, None).unwrap();
    assert!(recommendations(&body, Some(B)).is_err());
    body["items"][1]["rank"] = json!(1);
    assert!(recommendations(&body, None).is_err());
    body["items"][1] = json!({"courseId":A,"rank":3});
    assert!(recommendations(&body, None).is_err());
    body["items"] = json!(vec![json!({"courseId":A,"rank":1}); 5]);
    assert_eq!(
      recommendations(&body, None).unwrap_err(),
      "RECOMMENDATION_LIMIT"
    );
  }

  #[test]
  fn graph_checks_projection_scope_and_edge_endpoints() {
    let mut body = json!({"networkAvailability":"READY","projectionId":A,
      "nodes":[{"courseId":A,"nodeType":"COURSE","nodeKey":"c"}],"edges":[]});
    graph(&body, None).unwrap();
    assert!(graph(&body, Some(A)).is_err());
    body["nodes"].as_array_mut().unwrap().push(json!({
      "courseId":A,"nodeType":"SECTION","nodeKey":"s","sectionId":B
    }));
    body["edges"] = json!([{"source":"c","target":"s"}]);
    graph(&body, Some(A)).unwrap();
    assert!(graph(&body, Some(B)).is_err());
    assert!(graph(&body, None).is_err());
    body["edges"][0]["target"] = json!("absent");
    assert!(graph(&body, Some(A)).is_err());
    body["edges"] = json!([]);
    body["projectionId"] = Value::Null;
    assert!(graph(&body, Some(A)).is_err());
  }

  #[test]
  fn node_search_requires_every_title_to_match_the_requested_term() {
    let nodes = [
      json!({"courseId":A,"title":"分布函数"}),
      json!({"courseId":B,"title":"特征函数"}),
    ];
    search(&nodes, "函数").unwrap();
    assert!(search(&[], "函数").is_err());
    assert!(search(&nodes, "分布").is_err());
  }
}
