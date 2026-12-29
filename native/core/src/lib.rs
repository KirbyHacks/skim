use std::collections::{BTreeMap, BTreeSet};
use std::fmt;

use serde::{Deserialize, Serialize};
use serde_json::Value;

pub const MAX_INPUT_BYTES: usize = 1024 * 1024;
pub const MAX_THREADS: usize = 12;
pub const MAX_ROWS_PER_THREAD: usize = 40;
pub const MAX_ROWS_TOTAL: usize = 200;
pub const MAX_TOTAL_TEXT_BYTES: usize = 256 * 1024;
pub const MAX_MESSAGE_TEXT_BYTES: usize = 4 * 1024;
pub const MAX_TITLE_CHARS: usize = 256;
pub const MAX_CONTEXT_CHARS: usize = 256;
pub const MAX_ID_CHARS: usize = 256;
pub const MAX_SOURCES: usize = 64;

const ELLIPSIS: &str = "…";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CoreError {
    code: &'static str,
    detail: String,
}

impl CoreError {
    pub fn new(code: &'static str, detail: impl Into<String>) -> Self {
        Self {
            code,
            detail: detail.into(),
        }
    }

    pub fn code(&self) -> &'static str {
        self.code
    }

    pub fn detail(&self) -> &str {
        &self.detail
    }

    pub fn to_json(&self) -> String {
        #[derive(Serialize)]
        struct ErrorOutput<'a> {
            ok: bool,
            error: &'a str,
        }

        serde_json::to_string(&ErrorOutput {
            ok: false,
            error: self.code,
        })
        .unwrap_or_else(|_| "{\"ok\":false,\"error\":\"serialization_error\"}".to_string())
    }
}

impl fmt::Display for CoreError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        if self.detail.is_empty() {
            formatter.write_str(self.code)
        } else {
            write!(formatter, "{}: {}", self.code, self.detail)
        }
    }
}

impl std::error::Error for CoreError {}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Message {
    pub id: String,
    pub sender: String,
    pub text: String,
    pub timestamp: i64,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct Thread {
    thread_id: String,
    title: String,
    context: String,
    preview: String,
    unread: u64,
    reply_available: bool,
    content_available: bool,
    updated_at: i64,
    messages: Vec<Message>,
    #[serde(skip)]
    last_seq: u64,
    #[serde(skip)]
    created_seq: u64,
}

#[derive(Debug, Clone)]
struct Source {
    thread_id: String,
    title: String,
    context: String,
    revision: u64,
    reply_available: bool,
    content_available: bool,
    messages: Vec<Message>,
    unread: u64,
    last_seq: u64,
    snapshot_seq: u64,
}

#[derive(Debug, Default)]
struct Changes {
    changed: BTreeSet<String>,
    removed: Vec<String>,
    evicted: Vec<String>,
    evicted_sources: Vec<String>,
}

impl Changes {
    fn finish(self) -> EventResult {
        EventResult {
            changed: self.changed.into_iter().collect(),
            removed: self.removed,
            evicted: self.evicted,
            evicted_sources: self.evicted_sources,
        }
    }
}

#[derive(Debug)]
struct EventResult {
    changed: Vec<String>,
    removed: Vec<String>,
    evicted: Vec<String>,
    evicted_sources: Vec<String>,
}

enum SourceRemoval {
    ThreadRemains(String),
    ThreadRemoved(String),
}

#[derive(Debug, Deserialize)]
struct ResetEvent {
    session: u64,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct SnapshotEvent {
    source_id: String,
    thread_id: String,
    title: String,
    context: String,
    revision: u64,
    baseline: bool,
    #[serde(default)]
    count_newer: bool,
    reply_available: bool,
    content_available: bool,
    messages: Vec<MessageInput>,
}

#[derive(Debug, Deserialize)]
struct MessageInput {
    #[serde(default)]
    id: Option<String>,
    sender: String,
    text: String,
    timestamp: i64,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct RemoveEvent {
    source_id: String,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ThreadEvent {
    thread_id: String,
}

#[derive(Debug, Deserialize)]
struct VisibilityEvent {
    visible: bool,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct CapabilityEvent {
    source_id: String,
    revision: u64,
    reply_available: bool,
    content_available: bool,
}

#[derive(Debug)]
pub struct Core {
    session: u64,
    sequence: u64,
    selected_thread_id: Option<String>,
    visible: bool,
    threads: BTreeMap<String, Thread>,
    sources: BTreeMap<String, Source>,
}

impl Default for Core {
    fn default() -> Self {
        Self::new()
    }
}

impl Core {
    pub fn new() -> Self {
        Self {
            session: 1,
            sequence: 0,
            selected_thread_id: None,
            visible: false,
            threads: BTreeMap::new(),
            sources: BTreeMap::new(),
        }
    }

    pub fn reset(&mut self) {
        *self = Self::new();
    }

    pub fn handle(&mut self, input: &str) -> Result<String, CoreError> {
        let result = match self.process(input) {
            Ok(result) => result,
            Err(error) => return Ok(error.to_json()),
        };

        let changed_threads: Vec<&Thread> = result
            .changed
            .iter()
            .filter_map(|thread_id| self.threads.get(thread_id))
            .collect();

        #[derive(Serialize)]
        #[serde(rename_all = "camelCase")]
        struct SuccessOutput<'a> {
            ok: bool,
            session: u64,
            sequence: u64,
            selected_thread_id: Option<&'a str>,
            unread_total: u64,
            changed_threads: Vec<&'a Thread>,
            removed_thread_ids: Vec<String>,
            evicted_thread_ids: Vec<String>,
            evicted_source_ids: Vec<String>,
        }

        let output = SuccessOutput {
            ok: true,
            session: self.session,
            sequence: self.sequence,
            selected_thread_id: self.selected_thread_id.as_deref(),
            unread_total: self.unread_total(),
            changed_threads,
            removed_thread_ids: result.removed,
            evicted_thread_ids: result.evicted,
            evicted_source_ids: result.evicted_sources,
        };

        serde_json::to_string(&output)
            .map_err(|error| CoreError::new("serialization_error", error.to_string()))
    }

    fn process(&mut self, input: &str) -> Result<EventResult, CoreError> {
        let (event_type, session, value) = parse_event(input)?;

        match event_type.as_str() {
            "reset" => {
                let event: ResetEvent = deserialize_event(value)?;
                if event.session < self.session {
                    return Err(stale_session());
                }
                Ok(self.apply_reset(event.session))
            }
            "snapshot" => {
                if session != self.session {
                    return Err(stale_session());
                }
                let event: SnapshotEvent = deserialize_event(value)?;
                self.apply_snapshot(event)
            }
            "remove" => {
                if session != self.session {
                    return Err(stale_session());
                }
                let event: RemoveEvent = deserialize_event(value)?;
                self.apply_remove(event)
            }
            "select" => {
                if session != self.session {
                    return Err(stale_session());
                }
                let event: ThreadEvent = deserialize_event(value)?;
                self.apply_select(event)
            }
            "seen" => {
                if session != self.session {
                    return Err(stale_session());
                }
                let event: ThreadEvent = deserialize_event(value)?;
                self.apply_seen(event)
            }
            "visibility" => {
                if session != self.session {
                    return Err(stale_session());
                }
                let event: VisibilityEvent = deserialize_event(value)?;
                Ok(self.apply_visibility(event))
            }
            "capability" => {
                if session != self.session {
                    return Err(stale_session());
                }
                let event: CapabilityEvent = deserialize_event(value)?;
                self.apply_capability(event)
            }
            _ => Err(CoreError::new(
                "unknown_type",
                format!("unknown event type: {event_type}"),
            )),
        }
    }

    fn apply_reset(&mut self, session: u64) -> EventResult {
        self.sequence = self.sequence.saturating_add(1);
        let removed: Vec<String> = self.threads.keys().cloned().collect();
        self.threads.clear();
        self.sources.clear();
        self.selected_thread_id = None;
        self.visible = false;
        self.session = session;
        EventResult {
            changed: Vec::new(),
            removed,
            evicted: Vec::new(),
            evicted_sources: Vec::new(),
        }
    }

    fn apply_snapshot(&mut self, event: SnapshotEvent) -> Result<EventResult, CoreError> {
        validate_id(&event.source_id, "source_id")?;
        validate_id(&event.thread_id, "thread_id")?;

        if let Some(source) = self.sources.get(&event.source_id)
            && event.revision < source.revision
        {
            return Err(CoreError::new(
                "stale_revision",
                "snapshot revision is older than the source revision",
            ));
        }

        let title = truncate_chars(&event.title, MAX_TITLE_CHARS);
        let context = truncate_chars(&event.context, MAX_CONTEXT_CHARS);
        let incoming: Vec<Message> = event
            .messages
            .iter()
            .map(|message| Message {
                id: truncate_chars(message.id.as_deref().unwrap_or(""), MAX_ID_CHARS),
                sender: truncate_chars(&message.sender, MAX_ID_CHARS),
                text: truncate_utf8_with_ellipsis(&message.text, MAX_MESSAGE_TEXT_BYTES),
                timestamp: message.timestamp,
            })
            .collect();

        self.sequence = self.sequence.saturating_add(1);
        let mut changes = Changes::default();

        let previous_thread = self
            .sources
            .get(&event.source_id)
            .map(|source| source.thread_id.clone());
        if let Some(thread_id) = previous_thread
            && thread_id != event.thread_id
        {
            match self.remove_source(&event.source_id) {
                Some(SourceRemoval::ThreadRemains(thread_id)) => {
                    changes.changed.insert(thread_id);
                }
                Some(SourceRemoval::ThreadRemoved(thread_id)) => {
                    changes.removed.push(thread_id);
                }
                None => {}
            }
        }

        let mut selected_visible =
            self.selected_thread_id.as_deref() == Some(event.thread_id.as_str()) && self.visible;

        if let Some(source) = self.sources.get_mut(&event.source_id) {
            let (messages, appended) = diff_messages(
                &source.messages,
                &incoming,
                event.baseline,
                event.count_newer,
            );
            source.messages = messages;
            source.title = title;
            source.context = context;
            source.revision = event.revision;
            source.reply_available = event.reply_available;
            source.content_available = event.content_available;
            source.last_seq = self.sequence;
            source.snapshot_seq = self.sequence;
            if !selected_visible {
                source.unread = source.unread.saturating_add(appended);
            }
        } else {
            self.evict_source_if_full(&event.source_id, &event.thread_id, &mut changes);
            selected_visible = self.selected_thread_id.as_deref() == Some(event.thread_id.as_str())
                && self.visible;
            let initial_unread = if event.baseline || selected_visible {
                0
            } else {
                unread_rows(&incoming, event.count_newer)
            };
            let source = Source {
                thread_id: event.thread_id.clone(),
                title,
                context,
                revision: event.revision,
                reply_available: event.reply_available,
                content_available: event.content_available,
                messages: incoming,
                unread: initial_unread,
                last_seq: self.sequence,
                snapshot_seq: self.sequence,
            };
            self.sources.insert(event.source_id.clone(), source);
        }

        if selected_visible {
            self.zero_unread(&event.thread_id);
        }
        self.rebuild_thread(&event.thread_id);
        changes.changed.insert(event.thread_id.clone());
        self.enforce_bounds(&mut changes);

        Ok(changes.finish())
    }

    fn apply_remove(&mut self, event: RemoveEvent) -> Result<EventResult, CoreError> {
        validate_id(&event.source_id, "source_id")?;
        self.sequence = self.sequence.saturating_add(1);
        let mut changes = Changes::default();
        match self.remove_source(&event.source_id) {
            Some(SourceRemoval::ThreadRemains(thread_id)) => {
                changes.changed.insert(thread_id);
            }
            Some(SourceRemoval::ThreadRemoved(thread_id)) => {
                changes.removed.push(thread_id);
            }
            None => {}
        }
        Ok(changes.finish())
    }

    fn apply_select(&mut self, event: ThreadEvent) -> Result<EventResult, CoreError> {
        validate_id(&event.thread_id, "thread_id")?;
        self.sequence = self.sequence.saturating_add(1);
        self.selected_thread_id = Some(event.thread_id.clone());
        let mut changes = Changes::default();
        if self.threads.contains_key(&event.thread_id) {
            self.zero_unread(&event.thread_id);
            self.rebuild_thread(&event.thread_id);
            changes.changed.insert(event.thread_id);
        }
        Ok(changes.finish())
    }

    fn apply_seen(&mut self, event: ThreadEvent) -> Result<EventResult, CoreError> {
        validate_id(&event.thread_id, "thread_id")?;
        self.sequence = self.sequence.saturating_add(1);
        let mut changes = Changes::default();
        if self.threads.contains_key(&event.thread_id) {
            self.zero_unread(&event.thread_id);
            self.rebuild_thread(&event.thread_id);
            changes.changed.insert(event.thread_id);
        }
        Ok(changes.finish())
    }

    fn apply_visibility(&mut self, event: VisibilityEvent) -> EventResult {
        self.sequence = self.sequence.saturating_add(1);
        self.visible = event.visible;
        let mut changes = Changes::default();
        if event.visible
            && let Some(thread_id) = self.selected_thread_id.clone()
            && self.threads.contains_key(&thread_id)
        {
            self.zero_unread(&thread_id);
            self.rebuild_thread(&thread_id);
            changes.changed.insert(thread_id);
        }
        changes.finish()
    }

    fn apply_capability(&mut self, event: CapabilityEvent) -> Result<EventResult, CoreError> {
        validate_id(&event.source_id, "source_id")?;
        let Some(source) = self.sources.get(&event.source_id) else {
            return Err(CoreError::new(
                "unknown_source",
                "capability event references an unknown source",
            ));
        };
        if event.revision < source.revision {
            return Err(CoreError::new(
                "stale_revision",
                "capability revision is older than the source revision",
            ));
        }
        let thread_id = source.thread_id.clone();

        self.sequence = self.sequence.saturating_add(1);
        let Some(source) = self.sources.get_mut(&event.source_id) else {
            return Err(CoreError::new(
                "unknown_source",
                "capability event references an unknown source",
            ));
        };
        source.revision = event.revision;
        source.reply_available = event.reply_available;
        source.content_available = event.content_available;
        source.last_seq = self.sequence;

        self.rebuild_thread(&thread_id);
        let mut changes = Changes::default();
        changes.changed.insert(thread_id);
        Ok(changes.finish())
    }

    fn remove_source(&mut self, source_id: &str) -> Option<SourceRemoval> {
        let source = self.sources.remove(source_id)?;
        let thread_id = source.thread_id;
        if self
            .sources
            .values()
            .any(|source| source.thread_id == thread_id)
        {
            self.rebuild_thread(&thread_id);
            Some(SourceRemoval::ThreadRemains(thread_id))
        } else {
            self.threads.remove(&thread_id);
            if self.selected_thread_id.as_deref() == Some(thread_id.as_str()) {
                self.selected_thread_id = None;
            }
            Some(SourceRemoval::ThreadRemoved(thread_id))
        }
    }

    fn evict_source_if_full(
        &mut self,
        new_source_id: &str,
        target_thread_id: &str,
        changes: &mut Changes,
    ) {
        if self.sources.len() < MAX_SOURCES {
            return;
        }
        let selected = self.selected_thread_id.clone();
        let victim = self
            .sources
            .iter()
            .filter(|(source_id, _)| source_id.as_str() != new_source_id)
            .min_by_key(|(source_id, source)| {
                (
                    selected.as_deref() == Some(source.thread_id.as_str()),
                    source.thread_id.as_str() == target_thread_id,
                    source.last_seq,
                    source_id.as_str(),
                )
            })
            .map(|(source_id, _)| source_id.clone());

        if let Some(victim_id) = victim {
            changes.evicted_sources.push(victim_id.clone());
            match self.remove_source(&victim_id) {
                Some(SourceRemoval::ThreadRemains(thread_id)) => {
                    changes.changed.insert(thread_id);
                }
                Some(SourceRemoval::ThreadRemoved(thread_id)) if thread_id != target_thread_id => {
                    changes.evicted.push(thread_id);
                }
                Some(SourceRemoval::ThreadRemoved(_)) => {}
                None => {}
            }
        }
    }

    fn enforce_bounds(&mut self, changes: &mut Changes) {
        while self.threads.len() > MAX_THREADS {
            let Some(thread_id) = self.evict_oldest_thread() else {
                break;
            };
            changes.evicted.push(thread_id);
        }

        while self.total_text_bytes() > MAX_TOTAL_TEXT_BYTES && self.threads.len() > 1 {
            let Some(thread_id) = self.evict_oldest_thread() else {
                break;
            };
            changes.evicted.push(thread_id);
        }

        let thread_ids: Vec<String> = self.threads.keys().cloned().collect();
        for thread_id in thread_ids {
            while self
                .threads
                .get(&thread_id)
                .is_some_and(|thread| thread.messages.len() > MAX_ROWS_PER_THREAD)
            {
                if !self.trim_oldest_row_in_thread(&thread_id) {
                    break;
                }
                changes.changed.insert(thread_id.clone());
            }
        }

        while self.total_rows() > MAX_ROWS_TOTAL {
            if !self.trim_oldest_row_global(changes) {
                break;
            }
        }

        while self.total_text_bytes() > MAX_TOTAL_TEXT_BYTES {
            if !self.trim_oldest_row_global(changes) {
                break;
            }
        }
    }

    fn evict_oldest_thread(&mut self) -> Option<String> {
        let selected = self.selected_thread_id.clone();
        let victim = if self.threads.len() > 1 {
            self.threads
                .values()
                .filter(|thread| selected.as_deref() != Some(thread.thread_id.as_str()))
                .min_by_key(|thread| {
                    (
                        thread.last_seq,
                        thread.created_seq,
                        thread.thread_id.as_str(),
                    )
                })
        } else {
            self.threads.values().min_by_key(|thread| {
                (
                    thread.last_seq,
                    thread.created_seq,
                    thread.thread_id.as_str(),
                )
            })
        }
        .map(|thread| thread.thread_id.clone())?;

        self.sources.retain(|_, source| source.thread_id != victim);
        self.threads.remove(&victim);
        if self.selected_thread_id.as_deref() == Some(victim.as_str()) {
            self.selected_thread_id = None;
        }
        Some(victim)
    }

    fn trim_oldest_row_in_thread(&mut self, thread_id: &str) -> bool {
        let mut rows: Vec<(i64, u64, String, usize)> = Vec::new();
        for (source_id, source) in self
            .sources
            .iter()
            .filter(|(_, source)| source.thread_id.as_str() == thread_id)
        {
            for (index, message) in source.messages.iter().enumerate() {
                rows.push((
                    message.timestamp,
                    source.snapshot_seq,
                    source_id.clone(),
                    index,
                ));
            }
        }

        let Some((_, _, source_id, index)) = rows.into_iter().min() else {
            return false;
        };
        let Some(source) = self.sources.get_mut(&source_id) else {
            return false;
        };
        if index >= source.messages.len() {
            return false;
        }
        source.messages.remove(index);
        self.rebuild_thread(thread_id);
        true
    }

    fn trim_oldest_row_global(&mut self, changes: &mut Changes) -> bool {
        let mut rows: Vec<(i64, u64, String, u64, String, usize)> = Vec::new();
        for (thread_id, thread) in &self.threads {
            for (source_id, source) in self
                .sources
                .iter()
                .filter(|(_, source)| source.thread_id.as_str() == thread_id.as_str())
            {
                for (index, message) in source.messages.iter().enumerate() {
                    rows.push((
                        message.timestamp,
                        thread.last_seq,
                        thread_id.clone(),
                        source.snapshot_seq,
                        source_id.clone(),
                        index,
                    ));
                }
            }
        }

        let Some((_, _, thread_id, _, source_id, index)) = rows.into_iter().min() else {
            return false;
        };
        let Some(source) = self.sources.get_mut(&source_id) else {
            return false;
        };
        if index >= source.messages.len() {
            return false;
        }
        source.messages.remove(index);
        self.rebuild_thread(&thread_id);
        changes.changed.insert(thread_id);
        true
    }

    fn rebuild_thread(&mut self, thread_id: &str) {
        let mut sources: Vec<(&String, &Source)> = self
            .sources
            .iter()
            .filter(|(_, source)| source.thread_id.as_str() == thread_id)
            .collect();
        if sources.is_empty() {
            self.threads.remove(thread_id);
            return;
        }
        sources.sort_by(|(left_id, left), (right_id, right)| {
            (left.snapshot_seq, left_id.as_str()).cmp(&(right.snapshot_seq, right_id.as_str()))
        });

        let mut messages = Vec::new();
        let mut unread = 0u64;
        let mut reply_available = false;
        let mut content_available = false;
        let mut last_seq = 0u64;
        for (_, source) in &sources {
            messages.extend_from_slice(&source.messages);
            unread = unread.saturating_add(source.unread);
            reply_available |= source.reply_available;
            content_available |= source.content_available;
            last_seq = last_seq.max(source.last_seq);
        }

        let Some((_, latest)) = sources.last() else {
            return;
        };
        let title = latest.title.clone();
        let context = latest.context.clone();
        drop(sources);

        let preview = messages
            .last()
            .map(|message| message.text.clone())
            .unwrap_or_default();
        let updated_at = messages
            .last()
            .map(|message| message.timestamp)
            .unwrap_or(0);
        let created_seq = self
            .threads
            .get(thread_id)
            .map(|thread| thread.created_seq)
            .unwrap_or(self.sequence);

        let thread = Thread {
            thread_id: thread_id.to_string(),
            title,
            context,
            preview,
            unread,
            reply_available,
            content_available,
            updated_at,
            messages,
            last_seq,
            created_seq,
        };
        self.threads.insert(thread_id.to_string(), thread);
    }

    fn zero_unread(&mut self, thread_id: &str) {
        for source in self.sources.values_mut() {
            if source.thread_id.as_str() == thread_id {
                source.unread = 0;
            }
        }
    }

    fn unread_total(&self) -> u64 {
        self.threads
            .values()
            .fold(0u64, |total, thread| total.saturating_add(thread.unread))
    }

    fn total_rows(&self) -> usize {
        self.threads
            .values()
            .map(|thread| thread.messages.len())
            .sum()
    }

    fn total_text_bytes(&self) -> usize {
        self.threads
            .values()
            .flat_map(|thread| thread.messages.iter())
            .map(|message| message.text.len())
            .sum()
    }
}

fn parse_event(input: &str) -> Result<(String, u64, Value), CoreError> {
    if input.len() > MAX_INPUT_BYTES {
        return Err(CoreError::new(
            "input_too_large",
            format!("input exceeds {MAX_INPUT_BYTES} bytes"),
        ));
    }

    let value: Value = serde_json::from_str(input)
        .map_err(|error| CoreError::new("malformed_json", error.to_string()))?;
    let object = value
        .as_object()
        .ok_or_else(|| CoreError::new("invalid_event", "event must be a JSON object"))?;
    let event_type = object
        .get("type")
        .and_then(Value::as_str)
        .ok_or_else(|| CoreError::new("invalid_event", "missing or invalid type"))?
        .to_string();
    let session = object
        .get("session")
        .and_then(Value::as_u64)
        .ok_or_else(|| CoreError::new("invalid_event", "missing or invalid session"))?;

    Ok((event_type, session, value))
}

fn deserialize_event<T: for<'de> Deserialize<'de>>(value: Value) -> Result<T, CoreError> {
    serde_json::from_value(value)
        .map_err(|error| CoreError::new("invalid_event", error.to_string()))
}

fn stale_session() -> CoreError {
    CoreError::new(
        "stale_session",
        "event session does not match the current session",
    )
}

fn validate_id(value: &str, field: &'static str) -> Result<(), CoreError> {
    if value.is_empty() {
        let code = if field == "source_id" {
            "empty_source_id"
        } else {
            "empty_thread_id"
        };
        return Err(CoreError::new(code, format!("{field} is empty")));
    }
    if value.chars().count() > MAX_ID_CHARS {
        return Err(CoreError::new(
            "id_too_long",
            format!("{field} exceeds {MAX_ID_CHARS} characters"),
        ));
    }
    Ok(())
}

fn unread_rows(rows: &[Message], incoming_only: bool) -> u64 {
    rows.iter()
        .filter(|row| !incoming_only || !row.sender.is_empty())
        .count() as u64
}

fn diff_messages(
    old: &[Message],
    incoming: &[Message],
    baseline: bool,
    count_newer: bool,
) -> (Vec<Message>, u64) {
    if old.is_empty() {
        let appended = if baseline {
            0
        } else {
            unread_rows(incoming, count_newer)
        };
        return (incoming.to_vec(), appended);
    }

    let overlap = overlap_len(old, incoming);
    if overlap == 0 {
        let latest = old.iter().map(|m| m.timestamp).max().unwrap_or(0);
        let appended = if count_newer && !baseline && latest > 0 {
            incoming
                .iter()
                .filter(|m| m.timestamp > latest && !m.sender.is_empty())
                .count() as u64
        } else {
            0
        };
        return (incoming.to_vec(), appended);
    }

    let mut merged = Vec::with_capacity(old.len() + incoming.len() - overlap);
    merged.extend_from_slice(old);
    merged.extend_from_slice(&incoming[overlap..]);
    let appended = if baseline {
        0
    } else {
        unread_rows(&incoming[overlap..], count_newer)
    };
    (merged, appended)
}

fn overlap_len(old: &[Message], incoming: &[Message]) -> usize {
    let max = old.len().min(incoming.len());
    for length in (1..=max).rev() {
        if old[old.len() - length..] == incoming[..length] {
            return length;
        }
    }
    0
}

fn truncate_chars(value: &str, max_chars: usize) -> String {
    match value.char_indices().nth(max_chars) {
        Some((index, _)) => value[..index].to_string(),
        None => value.to_string(),
    }
}

fn truncate_utf8_with_ellipsis(value: &str, max_bytes: usize) -> String {
    if value.len() <= max_bytes {
        return value.to_string();
    }
    if max_bytes < ELLIPSIS.len() {
        let mut end = max_bytes.min(value.len());
        while end > 0 && !value.is_char_boundary(end) {
            end -= 1;
        }
        return value[..end].to_string();
    }

    let budget = max_bytes - ELLIPSIS.len();
    let mut end = budget.min(value.len());
    while end > 0 && !value.is_char_boundary(end) {
        end -= 1;
    }
    let mut output = String::with_capacity(end + ELLIPSIS.len());
    output.push_str(&value[..end]);
    output.push_str(ELLIPSIS);
    output
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{Value, json};

    fn snapshot(
        session: u64,
        source_id: &str,
        thread_id: &str,
        revision: u64,
        baseline: bool,
        messages: Value,
    ) -> String {
        json!({
            "type": "snapshot",
            "session": session,
            "sourceId": source_id,
            "threadId": thread_id,
            "title": "Title",
            "context": "Context",
            "revision": revision,
            "baseline": baseline,
            "replyAvailable": true,
            "contentAvailable": true,
            "messages": messages,
        })
        .to_string()
    }

    fn msg(id: &str, sender: &str, text: &str, timestamp: i64) -> Value {
        json!({
            "id": id,
            "sender": sender,
            "text": text,
            "timestamp": timestamp,
        })
    }

    fn msg_no_id(sender: &str, text: &str, timestamp: i64) -> Value {
        json!({
            "sender": sender,
            "text": text,
            "timestamp": timestamp,
        })
    }

    fn capability(
        session: u64,
        source_id: &str,
        revision: u64,
        reply_available: bool,
        content_available: bool,
    ) -> String {
        json!({
            "type": "capability",
            "session": session,
            "sourceId": source_id,
            "revision": revision,
            "replyAvailable": reply_available,
            "contentAvailable": content_available,
        })
        .to_string()
    }

    fn remove(session: u64, source_id: &str) -> String {
        json!({
            "type": "remove",
            "session": session,
            "sourceId": source_id,
        })
        .to_string()
    }

    fn select(session: u64, thread_id: &str) -> String {
        json!({
            "type": "select",
            "session": session,
            "threadId": thread_id,
        })
        .to_string()
    }

    fn seen(session: u64, thread_id: &str) -> String {
        json!({
            "type": "seen",
            "session": session,
            "threadId": thread_id,
        })
        .to_string()
    }

    fn visibility(session: u64, visible: bool) -> String {
        json!({
            "type": "visibility",
            "session": session,
            "visible": visible,
        })
        .to_string()
    }

    fn reset(session: u64) -> String {
        json!({
            "type": "reset",
            "session": session,
        })
        .to_string()
    }

    fn handle(core: &mut Core, input: &str) -> Value {
        let output = core.handle(input).expect("core handle returns JSON");
        serde_json::from_str(&output).expect("core output is valid JSON")
    }

    fn assert_ok(value: &Value) -> &Value {
        assert_eq!(value["ok"], true, "expected ok: {value}");
        value
    }

    fn assert_error(value: &Value, code: &str) {
        assert_eq!(value["ok"], false, "expected error: {value}");
        assert_eq!(value["error"], code);
    }

    fn changed_thread<'a>(value: &'a Value, thread_id: &str) -> &'a Value {
        value["changedThreads"]
            .as_array()
            .expect("changedThreads array")
            .iter()
            .find(|thread| thread["threadId"] == thread_id)
            .unwrap_or_else(|| panic!("thread {thread_id} not in changedThreads: {value}"))
    }

    fn messages_of(thread: &Value) -> &Vec<Value> {
        thread["messages"].as_array().expect("messages array")
    }

    fn texts(thread: &Value) -> Vec<&str> {
        messages_of(thread)
            .iter()
            .map(|message| message["text"].as_str().expect("message text"))
            .collect()
    }

    fn timestamps(thread: &Value) -> Vec<i64> {
        messages_of(thread)
            .iter()
            .map(|message| message["timestamp"].as_i64().expect("message timestamp"))
            .collect()
    }

    #[test]
    fn replay_snapshot_adds_no_duplicates() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                1,
                true,
                json!([msg("a", "A", "hello", 1), msg("b", "B", "world", 2)]),
            ),
        );
        assert_ok(&first);
        let thread = changed_thread(&first, "t1");
        assert_eq!(texts(thread), vec!["hello", "world"]);
        assert_eq!(thread["unread"], 0);

        let second = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                2,
                false,
                json!([msg("a", "A", "hello", 1), msg("b", "B", "world", 2)]),
            ),
        );
        assert_ok(&second);
        let thread = changed_thread(&second, "t1");
        assert_eq!(texts(thread), vec!["hello", "world"]);
        assert_eq!(thread["unread"], 0);
        assert_eq!(second["unreadTotal"], 0);
        assert_eq!(second["sequence"], 2);
    }

    #[test]
    fn overlap_appends_only_new_remainder() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                1,
                true,
                json!([msg("a", "A", "one", 1), msg("b", "B", "two", 2)]),
            ),
        );
        assert_ok(&first);

        let second = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                2,
                false,
                json!([msg("b", "B", "two", 2), msg("c", "C", "three", 3)]),
            ),
        );
        assert_ok(&second);
        let thread = changed_thread(&second, "t1");
        assert_eq!(texts(thread), vec!["one", "two", "three"]);
        assert_eq!(thread["unread"], 1);
        assert_eq!(second["unreadTotal"], 1);

        let third = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                3,
                false,
                json!([msg("c", "C", "three", 3), msg("d", "D", "four", 4)]),
            ),
        );
        assert_ok(&third);
        let thread = changed_thread(&third, "t1");
        assert_eq!(texts(thread), vec!["one", "two", "three", "four"]);
        assert_eq!(thread["unread"], 2);
    }

    #[test]
    fn identical_messages_at_different_timestamps_survive() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 1, true, json!([msg_no_id("A", "same", 1)])),
        );
        assert_ok(&first);

        let second = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                2,
                false,
                json!([msg_no_id("A", "same", 1), msg_no_id("A", "same", 2)]),
            ),
        );
        assert_ok(&second);
        let thread = changed_thread(&second, "t1");
        assert_eq!(texts(thread), vec!["same", "same"]);
        assert_eq!(timestamps(thread), vec![1, 2]);
        assert_eq!(thread["unread"], 1);
        assert_eq!(messages_of(thread)[0]["id"], "");
        assert_eq!(messages_of(thread)[1]["id"], "");

        let third = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                3,
                false,
                json!([msg_no_id("A", "same", 2), msg_no_id("A", "same", 3)]),
            ),
        );
        assert_ok(&third);
        let thread = changed_thread(&third, "t1");
        assert_eq!(timestamps(thread), vec![1, 2, 3]);
        assert_eq!(thread["unread"], 2);
    }

    #[test]
    fn identical_messages_with_same_timestamp_preserve_multiplicity() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                1,
                true,
                json!([msg("a", "A", "same", 1), msg("a", "A", "same", 1)]),
            ),
        );
        assert_ok(&first);
        assert_eq!(messages_of(changed_thread(&first, "t1")).len(), 2);

        let second = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                2,
                false,
                json!([
                    msg("a", "A", "same", 1),
                    msg("a", "A", "same", 1),
                    msg("a", "A", "same", 1)
                ]),
            ),
        );
        assert_ok(&second);
        let thread = changed_thread(&second, "t1");
        assert_eq!(messages_of(thread).len(), 3);
        assert_eq!(thread["unread"], 1);
    }

    #[test]
    fn baseline_never_increments_unread() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                1,
                true,
                json!([msg("a", "A", "one", 1), msg("b", "B", "two", 2)]),
            ),
        );
        assert_ok(&first);
        assert_eq!(changed_thread(&first, "t1")["unread"], 0);

        let second = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                2,
                true,
                json!([msg("b", "B", "two", 2), msg("c", "C", "three", 3)]),
            ),
        );
        assert_ok(&second);
        let thread = changed_thread(&second, "t1");
        assert_eq!(texts(thread), vec!["one", "two", "three"]);
        assert_eq!(thread["unread"], 0);

        let third = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                3,
                false,
                json!([msg("c", "C", "three", 3), msg("d", "D", "four", 4)]),
            ),
        );
        assert_ok(&third);
        assert_eq!(changed_thread(&third, "t1")["unread"], 1);
    }

    #[test]
    fn selected_visible_keeps_unread_zero() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 1, false, json!([msg("a", "A", "one", 1)])),
        );
        assert_ok(&first);
        assert_eq!(changed_thread(&first, "t1")["unread"], 1);

        let selected = handle(&mut core, &select(1, "t1"));
        assert_ok(&selected);
        assert_eq!(selected["selectedThreadId"], "t1");
        assert_eq!(selected["unreadTotal"], 0);

        let visible = handle(&mut core, &visibility(1, true));
        assert_ok(&visible);
        assert_eq!(visible["unreadTotal"], 0);

        let second = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                2,
                false,
                json!([msg("a", "A", "one", 1), msg("b", "B", "two", 2)]),
            ),
        );
        assert_ok(&second);
        let thread = changed_thread(&second, "t1");
        assert_eq!(texts(thread), vec!["one", "two"]);
        assert_eq!(thread["unread"], 0);
        assert_eq!(second["unreadTotal"], 0);

        let hidden = handle(&mut core, &visibility(1, false));
        assert_ok(&hidden);
        assert_eq!(hidden["changedThreads"], json!([]));

        let third = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                3,
                false,
                json!([msg("b", "B", "two", 2), msg("c", "C", "three", 3)]),
            ),
        );
        assert_ok(&third);
        let thread = changed_thread(&third, "t1");
        assert_eq!(texts(thread), vec!["one", "two", "three"]);
        assert_eq!(thread["unread"], 1);
        assert_eq!(third["unreadTotal"], 1);
    }

    #[test]
    fn select_and_seen_clear_unread() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 1, false, json!([msg("a", "A", "one", 1)])),
        );
        assert_ok(&first);
        assert_eq!(first["unreadTotal"], 1);

        let marked = handle(&mut core, &seen(1, "t1"));
        assert_ok(&marked);
        assert_eq!(marked["unreadTotal"], 0);
        assert_eq!(marked["selectedThreadId"], Value::Null);

        let second = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                2,
                false,
                json!([msg("a", "A", "one", 1), msg("b", "B", "two", 2)]),
            ),
        );
        assert_ok(&second);
        assert_eq!(second["unreadTotal"], 1);

        let selected = handle(&mut core, &select(1, "t1"));
        assert_ok(&selected);
        assert_eq!(selected["selectedThreadId"], "t1");
        assert_eq!(selected["unreadTotal"], 0);

        let third = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                3,
                false,
                json!([msg("b", "B", "two", 2), msg("c", "C", "three", 3)]),
            ),
        );
        assert_ok(&third);
        assert_eq!(third["unreadTotal"], 1);

        let visible = handle(&mut core, &visibility(1, true));
        assert_ok(&visible);
        assert_eq!(visible["unreadTotal"], 0);
    }

    #[test]
    fn remove_source_keeps_thread_until_last_source() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 1, false, json!([msg("a", "A", "one", 1)])),
        );
        assert_ok(&first);
        let second = handle(
            &mut core,
            &snapshot(1, "s2", "t1", 1, false, json!([msg("b", "B", "two", 2)])),
        );
        assert_ok(&second);
        let thread = changed_thread(&second, "t1");
        assert_eq!(texts(thread), vec!["one", "two"]);
        assert_eq!(thread["unread"], 2);

        let removed_one = handle(&mut core, &remove(1, "s1"));
        assert_ok(&removed_one);
        assert_eq!(removed_one["removedThreadIds"], json!([]));
        let thread = changed_thread(&removed_one, "t1");
        assert_eq!(texts(thread), vec!["two"]);
        assert_eq!(thread["unread"], 1);
        assert_eq!(removed_one["unreadTotal"], 1);

        let removed_two = handle(&mut core, &remove(1, "s2"));
        assert_ok(&removed_two);
        assert_eq!(removed_two["removedThreadIds"], json!(["t1"]));
        assert_eq!(removed_two["changedThreads"], json!([]));
        assert_eq!(removed_two["unreadTotal"], 0);
        assert_eq!(removed_two["selectedThreadId"], Value::Null);
        assert!(core.threads.is_empty());
        assert!(core.sources.is_empty());

        let removed_again = handle(&mut core, &remove(1, "s2"));
        assert_ok(&removed_again);
        assert_eq!(removed_again["removedThreadIds"], json!([]));
        assert_eq!(removed_again["changedThreads"], json!([]));
        assert_eq!(removed_again["sequence"], 5);
    }

    #[test]
    fn stale_session_is_rejected_without_state_change() {
        let mut core = Core::new();
        let reset_two = handle(&mut core, &reset(2));
        assert_ok(&reset_two);
        assert_eq!(reset_two["session"], 2);
        assert_eq!(reset_two["sequence"], 1);

        let stale = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 1, false, json!([msg("a", "A", "one", 1)])),
        );
        assert_error(&stale, "stale_session");
        assert_eq!(core.sequence, 1);
        assert_eq!(core.session, 2);
        assert!(core.threads.is_empty());

        let current = handle(
            &mut core,
            &snapshot(2, "s1", "t1", 1, false, json!([msg("a", "A", "one", 1)])),
        );
        assert_ok(&current);
        assert_eq!(current["sequence"], 2);

        let stale_reset = handle(&mut core, &reset(1));
        assert_error(&stale_reset, "stale_session");
        assert_eq!(core.session, 2);
        assert_eq!(core.sequence, 2);
        assert_eq!(core.threads.len(), 1);

        let reset_again = handle(&mut core, &reset(2));
        assert_ok(&reset_again);
        assert_eq!(reset_again["removedThreadIds"], json!(["t1"]));
        assert_eq!(reset_again["sequence"], 3);
        assert!(core.threads.is_empty());
    }

    #[test]
    fn reset_clears_state_and_reports_removed_threads() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 1, false, json!([msg("a", "A", "one", 1)])),
        );
        assert_ok(&first);
        let second = handle(
            &mut core,
            &snapshot(1, "s2", "t2", 1, false, json!([msg("b", "B", "two", 2)])),
        );
        assert_ok(&second);
        let selected = handle(&mut core, &select(1, "t1"));
        assert_ok(&selected);
        assert_eq!(selected["unreadTotal"], 1);

        let cleared = handle(&mut core, &reset(2));
        assert_ok(&cleared);
        assert_eq!(cleared["session"], 2);
        assert_eq!(cleared["sequence"], 4);
        assert_eq!(cleared["selectedThreadId"], Value::Null);
        assert_eq!(cleared["unreadTotal"], 0);
        assert_eq!(cleared["changedThreads"], json!([]));
        assert_eq!(cleared["removedThreadIds"], json!(["t1", "t2"]));
        assert_eq!(cleared["evictedThreadIds"], json!([]));
        assert!(core.threads.is_empty());
        assert!(core.sources.is_empty());
        assert!(!core.visible);

        let after_reset = handle(
            &mut core,
            &snapshot(2, "s1", "t1", 1, false, json!([msg("a", "A", "one", 1)])),
        );
        assert_ok(&after_reset);
        assert_eq!(after_reset["session"], 2);
        assert_eq!(after_reset["sequence"], 5);
        assert_eq!(after_reset["unreadTotal"], 1);
    }

    #[test]
    fn no_overlap_replaces_without_unread() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                1,
                true,
                json!([msg("a", "A", "one", 1), msg("b", "B", "two", 2)]),
            ),
        );
        assert_ok(&first);

        let second = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                2,
                false,
                json!([msg("c", "C", "three", 3), msg("d", "D", "four", 4)]),
            ),
        );
        assert_ok(&second);
        let thread = changed_thread(&second, "t1");
        assert_eq!(texts(thread), vec!["three", "four"]);
        assert_eq!(thread["unread"], 0);

        let third = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 3, false, json!([msg("e", "E", "five", 5)])),
        );
        assert_ok(&third);
        let thread = changed_thread(&third, "t1");
        assert_eq!(texts(thread), vec!["five"]);
        assert_eq!(thread["unread"], 0);
    }

    #[test]
    fn incoming_badge_excludes_own_rows_on_initial_and_appended_snapshots() {
        let mut core = Core::new();
        for revision in 1..=2 {
            let mut rows = vec![msg("a", "A", "hi", 1), msg("b", "", "self", 2)];
            if revision == 2 {
                rows.push(msg("c", "", "self again", 3));
            }
            let input = snapshot(1, "s1", "t1", revision, false, json!(rows));
            let mut event: Value = serde_json::from_str(&input).unwrap();
            event["countNewer"] = json!(true);
            let out = handle(&mut core, &event.to_string());
            assert_ok(&out);
            assert_eq!(out["unreadTotal"], 1);
        }
    }

    #[test]
    fn hidden_replacements_count_only_newer_incoming_messages() {
        let mut core = Core::new();
        let mut post = |revision, body: &str, time, baseline| {
            let input = snapshot(
                1,
                "s1",
                "t1",
                revision,
                baseline,
                json!([msg(body, "A", body, time)]),
            );
            let mut event: Value = serde_json::from_str(&input).unwrap();
            event["countNewer"] = json!(true);
            let out = handle(&mut core, &event.to_string());
            assert_ok(&out);
            out["unreadTotal"].as_u64().unwrap()
        };
        assert_eq!(post(1, "first", 1, true), 0);
        assert_eq!(post(2, "next", 2, false), 1);
        assert_eq!(post(3, "next", 2, false), 1);
        assert_eq!(post(4, "edited", 2, false), 1);
        assert_eq!(post(5, "last", 3, false), 2);
        assert_eq!(post(6, "resync", 4, true), 2);
    }

    #[test]
    fn message_edit_replaces_without_unread() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 1, true, json!([msg("a", "A", "hello", 1)])),
        );
        assert_ok(&first);

        let edited = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                1,
                false,
                json!([msg("a", "A", "hello edited", 1)]),
            ),
        );
        assert_ok(&edited);
        let thread = changed_thread(&edited, "t1");
        assert_eq!(texts(thread), vec!["hello edited"]);
        assert_eq!(thread["unread"], 0);
    }

    #[test]
    fn capability_updates_flags_without_messages() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 1, false, json!([msg("a", "A", "one", 1)])),
        );
        assert_ok(&first);
        let thread = changed_thread(&first, "t1");
        assert_eq!(thread["replyAvailable"], true);
        assert_eq!(thread["contentAvailable"], true);
        assert_eq!(thread["unread"], 1);

        let updated = handle(&mut core, &capability(1, "s1", 2, false, true));
        assert_ok(&updated);
        let thread = changed_thread(&updated, "t1");
        assert_eq!(messages_of(thread).len(), 1);
        assert_eq!(thread["unread"], 1);
        assert_eq!(thread["replyAvailable"], false);
        assert_eq!(thread["contentAvailable"], true);
        assert_eq!(updated["sequence"], 2);

        let same_revision = handle(&mut core, &capability(1, "s1", 2, true, false));
        assert_ok(&same_revision);
        let thread = changed_thread(&same_revision, "t1");
        assert_eq!(thread["replyAvailable"], true);
        assert_eq!(thread["contentAvailable"], false);

        let stale = handle(&mut core, &capability(1, "s1", 1, false, false));
        assert_error(&stale, "stale_revision");
        assert_eq!(core.sequence, 3);
        assert!(core.threads["t1"].reply_available);
        assert!(!core.threads["t1"].content_available);

        let missing = handle(&mut core, &capability(1, "missing", 1, true, true));
        assert_error(&missing, "unknown_source");
        assert_eq!(core.sequence, 3);
    }

    #[test]
    fn multiple_sources_aggregate_and_remove() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 1, false, json!([msg("a", "A", "one", 1)])),
        );
        assert_ok(&first);
        let second = handle(
            &mut core,
            &snapshot(1, "s2", "t1", 1, false, json!([msg("b", "B", "two", 2)])),
        );
        assert_ok(&second);
        let thread = changed_thread(&second, "t1");
        assert_eq!(texts(thread), vec!["one", "two"]);
        assert_eq!(thread["unread"], 2);

        let updated = handle(
            &mut core,
            &snapshot(
                1,
                "s1",
                "t1",
                2,
                false,
                json!([msg("a", "A", "one", 1), msg("c", "A", "three", 3)]),
            ),
        );
        assert_ok(&updated);
        let thread = changed_thread(&updated, "t1");
        assert_eq!(texts(thread), vec!["two", "one", "three"]);
        assert_eq!(thread["unread"], 3);
        assert_eq!(updated["unreadTotal"], 3);

        let removed = handle(&mut core, &remove(1, "s1"));
        assert_ok(&removed);
        let thread = changed_thread(&removed, "t1");
        assert_eq!(texts(thread), vec!["two"]);
        assert_eq!(thread["unread"], 1);
    }

    #[test]
    fn multiple_sources_flags_are_or_and_title_from_latest_snapshot() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &json!({
                "type": "snapshot",
                "session": 1,
                "sourceId": "s1",
                "threadId": "t1",
                "title": "One",
                "context": "First",
                "revision": 1,
                "baseline": true,
                "replyAvailable": true,
                "contentAvailable": false,
                "messages": [msg("a", "A", "one", 1)],
            })
            .to_string(),
        );
        assert_ok(&first);

        let second = handle(
            &mut core,
            &json!({
                "type": "snapshot",
                "session": 1,
                "sourceId": "s2",
                "threadId": "t1",
                "title": "Two",
                "context": "Second",
                "revision": 1,
                "baseline": true,
                "replyAvailable": false,
                "contentAvailable": true,
                "messages": [msg("b", "B", "two", 2)],
            })
            .to_string(),
        );
        assert_ok(&second);
        let thread = changed_thread(&second, "t1");
        assert_eq!(thread["title"], "Two");
        assert_eq!(thread["context"], "Second");
        assert_eq!(thread["replyAvailable"], true);
        assert_eq!(thread["contentAvailable"], true);
        assert_eq!(texts(thread), vec!["one", "two"]);

        let capability_s2 = handle(&mut core, &capability(1, "s2", 2, false, false));
        assert_ok(&capability_s2);
        let thread = changed_thread(&capability_s2, "t1");
        assert_eq!(thread["replyAvailable"], true);
        assert_eq!(thread["contentAvailable"], false);

        let capability_s1 = handle(&mut core, &capability(1, "s1", 2, false, false));
        assert_ok(&capability_s1);
        let thread = changed_thread(&capability_s1, "t1");
        assert_eq!(thread["replyAvailable"], false);
        assert_eq!(thread["contentAvailable"], false);

        let removed = handle(&mut core, &remove(1, "s2"));
        assert_ok(&removed);
        let thread = changed_thread(&removed, "t1");
        assert_eq!(thread["title"], "One");
        assert_eq!(thread["context"], "First");
        assert_eq!(texts(thread), vec!["one"]);
    }

    #[test]
    fn source_moving_threads_removes_empty_old_thread() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 1, true, json!([msg("a", "A", "one", 1)])),
        );
        assert_ok(&first);

        let moved = handle(
            &mut core,
            &snapshot(1, "s1", "t2", 2, false, json!([msg("b", "B", "two", 2)])),
        );
        assert_ok(&moved);
        assert_eq!(moved["removedThreadIds"], json!(["t1"]));
        let thread = changed_thread(&moved, "t2");
        assert_eq!(texts(thread), vec!["two"]);
        assert_eq!(thread["unread"], 1);
        assert!(!core.threads.contains_key("t1"));
        assert!(core.threads.contains_key("t2"));
    }

    #[test]
    fn stale_revision_is_rejected_without_state_change() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 2, true, json!([msg("a", "A", "one", 1)])),
        );
        assert_ok(&first);

        let stale_snapshot = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 1, false, json!([msg("b", "B", "two", 2)])),
        );
        assert_error(&stale_snapshot, "stale_revision");
        assert_eq!(core.sequence, 1);
        assert_eq!(core.threads["t1"].messages.len(), 1);

        let stale_capability = handle(&mut core, &capability(1, "s1", 1, false, false));
        assert_error(&stale_capability, "stale_revision");
        assert_eq!(core.sequence, 1);
        assert!(core.threads["t1"].reply_available);
    }

    #[test]
    fn unicode_truncation_respects_utf8_boundaries() {
        let mut core = Core::new();
        let long_text = "é".repeat(3000);
        let long_title = "😀".repeat(300);
        let long_context = "a".repeat(300);
        let long_id = "i".repeat(300);
        let long_sender = "s".repeat(300);
        let input = json!({
            "type": "snapshot",
            "session": 1,
            "sourceId": "s1",
            "threadId": "t1",
            "title": long_title,
            "context": long_context,
            "revision": 1,
            "baseline": true,
            "replyAvailable": true,
            "contentAvailable": true,
            "messages": [msg(&long_id, &long_sender, &long_text, 1)],
        })
        .to_string();

        let output = handle(&mut core, &input);
        assert_ok(&output);
        let thread = changed_thread(&output, "t1");
        let title = thread["title"].as_str().expect("title");
        let context = thread["context"].as_str().expect("context");
        assert_eq!(title.chars().count(), MAX_TITLE_CHARS);
        assert_eq!(context.chars().count(), MAX_CONTEXT_CHARS);

        let message = &messages_of(thread)[0];
        let text = message["text"].as_str().expect("text");
        assert!(text.len() <= MAX_MESSAGE_TEXT_BYTES);
        assert!(text.ends_with(ELLIPSIS));
        assert!(std::str::from_utf8(text.as_bytes()).is_ok());
        assert_eq!(thread["preview"].as_str().expect("preview"), text);
        assert_eq!(
            message["id"].as_str().expect("id").chars().count(),
            MAX_ID_CHARS
        );
        assert_eq!(
            message["sender"].as_str().expect("sender").chars().count(),
            MAX_ID_CHARS
        );

        let emoji_text = "😀".repeat(1500);
        let emoji_output = handle(
            &mut core,
            &snapshot(
                1,
                "s2",
                "t2",
                1,
                true,
                json!([msg("", "A", &emoji_text, 1)]),
            ),
        );
        assert_ok(&emoji_output);
        let thread = changed_thread(&emoji_output, "t2");
        let text = messages_of(thread)[0]["text"].as_str().expect("text");
        assert!(text.len() <= MAX_MESSAGE_TEXT_BYTES);
        assert!(text.ends_with(ELLIPSIS));
        assert_eq!(thread["preview"].as_str().expect("preview"), text);

        let exact_text = "a".repeat(MAX_MESSAGE_TEXT_BYTES);
        let exact_output = handle(
            &mut core,
            &snapshot(
                1,
                "s3",
                "t3",
                1,
                true,
                json!([msg("", "A", &exact_text, 1)]),
            ),
        );
        assert_ok(&exact_output);
        let thread = changed_thread(&exact_output, "t3");
        let text = messages_of(thread)[0]["text"].as_str().expect("text");
        assert_eq!(text.len(), MAX_MESSAGE_TEXT_BYTES);
        assert!(!text.ends_with(ELLIPSIS));
    }

    #[test]
    fn bounds_evict_oldest_inactive_threads() {
        let mut core = Core::new();
        for index in 0..MAX_THREADS {
            let thread_id = format!("t{index:02}");
            let source_id = format!("s{index:02}");
            let output = handle(
                &mut core,
                &snapshot(
                    1,
                    &source_id,
                    &thread_id,
                    1,
                    true,
                    json!([msg("", "A", "hello", index as i64 + 1)]),
                ),
            );
            assert_ok(&output);
        }
        assert_eq!(core.threads.len(), MAX_THREADS);

        let overflow = handle(
            &mut core,
            &snapshot(1, "s12", "t12", 1, true, json!([msg("", "A", "hello", 13)])),
        );
        assert_ok(&overflow);
        assert_eq!(overflow["evictedThreadIds"], json!(["t00"]));
        assert_eq!(core.threads.len(), MAX_THREADS);
        assert!(!core.threads.contains_key("t00"));
        assert!(core.threads.contains_key("t12"));

        let selected = handle(&mut core, &select(1, "t01"));
        assert_ok(&selected);
        assert_eq!(selected["selectedThreadId"], "t01");

        let protected = handle(
            &mut core,
            &snapshot(1, "s13", "t13", 1, true, json!([msg("", "A", "hello", 14)])),
        );
        assert_ok(&protected);
        assert_eq!(protected["evictedThreadIds"], json!(["t02"]));
        assert!(core.threads.contains_key("t01"));
        assert!(core.threads.contains_key("t13"));
        assert_eq!(protected["selectedThreadId"], "t01");
    }

    #[test]
    fn bounds_trim_rows_per_thread_and_globally() {
        let mut core = Core::new();
        let messages: Vec<Value> = (1..=50)
            .map(|index| msg("", "A", &format!("m{index}"), index))
            .collect();
        let output = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 1, false, json!(messages)),
        );
        assert_ok(&output);
        let thread = changed_thread(&output, "t1");
        assert_eq!(messages_of(thread).len(), MAX_ROWS_PER_THREAD);
        assert_eq!(timestamps(thread), (11..=50).collect::<Vec<i64>>());
        assert_eq!(thread["unread"], 50);
        assert_eq!(output["unreadTotal"], 50);
        assert_eq!(core.total_rows(), MAX_ROWS_PER_THREAD);

        let mut global = Core::new();
        for thread_index in 0..6 {
            let thread_id = format!("t{thread_index}");
            let source_id = format!("s{thread_index}");
            let messages: Vec<Value> = (1..=40)
                .map(|index| {
                    msg(
                        "",
                        "A",
                        &format!("m{thread_index}-{index}"),
                        (thread_index * 100 + index) as i64,
                    )
                })
                .collect();
            let output = handle(
                &mut global,
                &snapshot(1, &source_id, &thread_id, 1, true, json!(messages)),
            );
            assert_ok(&output);
            assert!(global.total_rows() <= MAX_ROWS_TOTAL);
            assert!(global.total_text_bytes() <= MAX_TOTAL_TEXT_BYTES);
            for thread in global.threads.values() {
                assert!(thread.messages.len() <= MAX_ROWS_PER_THREAD);
            }
        }
        assert_eq!(global.total_rows(), MAX_ROWS_TOTAL);
        assert_eq!(global.threads["t0"].messages.len(), 0);
        for thread_index in 1..6 {
            assert_eq!(
                global.threads[&format!("t{thread_index}")].messages.len(),
                MAX_ROWS_PER_THREAD
            );
        }
    }

    #[test]
    fn bounds_evict_threads_for_total_text() {
        let mut core = Core::new();
        let big_text = "a".repeat(MAX_MESSAGE_TEXT_BYTES);
        for thread_index in 0..3 {
            let thread_id = format!("t{thread_index}");
            let source_id = format!("s{thread_index}");
            let messages: Vec<Value> = (1..=40)
                .map(|index| msg("", "A", &big_text, (thread_index * 100 + index) as i64))
                .collect();
            let output = handle(
                &mut core,
                &snapshot(1, &source_id, &thread_id, 1, true, json!(messages)),
            );
            assert_ok(&output);
            assert!(core.total_text_bytes() <= MAX_TOTAL_TEXT_BYTES);
            assert!(core.threads.len() <= MAX_THREADS);
            if thread_index == 1 {
                assert_eq!(output["evictedThreadIds"], json!(["t0"]));
            }
            if thread_index == 2 {
                assert_eq!(output["evictedThreadIds"], json!(["t1"]));
            }
        }
        assert_eq!(core.threads.len(), 1);
        assert!(core.threads.contains_key("t2"));
        assert_eq!(
            core.total_text_bytes(),
            MAX_ROWS_PER_THREAD * MAX_MESSAGE_TEXT_BYTES
        );
    }

    #[test]
    fn active_thread_alone_is_trimmed_not_evicted() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 1, true, json!([msg("a", "A", "one", 1)])),
        );
        assert_ok(&first);
        let selected = handle(&mut core, &select(1, "t1"));
        assert_ok(&selected);
        let visible = handle(&mut core, &visibility(1, true));
        assert_ok(&visible);

        let messages: Vec<Value> = (1..=50)
            .map(|index| msg("", "A", &format!("m{index}"), index))
            .collect();
        let output = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 2, false, json!(messages)),
        );
        assert_ok(&output);
        assert_eq!(output["evictedThreadIds"], json!([]));
        assert_eq!(output["selectedThreadId"], "t1");
        let thread = changed_thread(&output, "t1");
        assert_eq!(messages_of(thread).len(), MAX_ROWS_PER_THREAD);
        assert_eq!(timestamps(thread), (11..=50).collect::<Vec<i64>>());
        assert_eq!(thread["unread"], 0);
        assert_eq!(core.threads.len(), 1);
    }

    #[test]
    fn source_map_is_bounded() {
        let mut core = Core::new();
        for index in 0..MAX_SOURCES {
            let output = handle(
                &mut core,
                &snapshot(
                    1,
                    &format!("s{index:03}"),
                    "t1",
                    1,
                    true,
                    json!([msg("", "A", &format!("m{index}"), index as i64)]),
                ),
            );
            assert_ok(&output);
        }
        assert_eq!(core.sources.len(), MAX_SOURCES);
        assert_eq!(core.threads.len(), 1);

        let overflow = handle(
            &mut core,
            &snapshot(1, "s999", "t1", 1, true, json!([msg("", "A", "new", 999)])),
        );
        assert_ok(&overflow);
        assert_eq!(core.sources.len(), MAX_SOURCES);
        assert!(!core.sources.contains_key("s000"));
        assert!(core.sources.contains_key("s999"));
        assert_eq!(overflow["evictedSourceIds"], json!(["s000"]));
        assert_eq!(core.threads.len(), 1);
    }

    #[test]
    fn source_map_eviction_can_remove_a_thread() {
        let mut core = Core::new();
        let first = handle(
            &mut core,
            &snapshot(1, "s000", "t0", 1, true, json!([msg("", "A", "zero", 0)])),
        );
        assert_ok(&first);
        for index in 1..MAX_SOURCES {
            let output = handle(
                &mut core,
                &snapshot(
                    1,
                    &format!("s{index:03}"),
                    "t1",
                    1,
                    true,
                    json!([msg("", "A", &format!("m{index}"), index as i64)]),
                ),
            );
            assert_ok(&output);
        }
        assert_eq!(core.sources.len(), MAX_SOURCES);
        assert_eq!(core.threads.len(), 2);

        let overflow = handle(
            &mut core,
            &snapshot(1, "s064", "t1", 1, true, json!([msg("", "A", "new", 64)])),
        );
        assert_ok(&overflow);
        assert_eq!(overflow["evictedThreadIds"], json!(["t0"]));
        assert_eq!(overflow["evictedSourceIds"], json!(["s000"]));
        assert_eq!(core.sources.len(), MAX_SOURCES);
        assert!(!core.sources.contains_key("s000"));
        assert!(core.sources.contains_key("s064"));
        assert!(!core.threads.contains_key("t0"));
        assert!(core.threads.contains_key("t1"));
    }

    #[test]
    fn source_eviction_reusing_victim_thread_keeps_new_source() {
        let mut core = Core::new();
        for index in 0..MAX_SOURCES - 1 {
            let output = handle(
                &mut core,
                &snapshot(
                    1,
                    &format!("s{index:03}"),
                    "t_selected",
                    1,
                    true,
                    json!([msg("", "A", &format!("m{index}"), index as i64)]),
                ),
            );
            assert_ok(&output);
        }
        let target = handle(
            &mut core,
            &snapshot(
                1,
                "target",
                "t_target",
                1,
                true,
                json!([msg("", "A", "old", 0)]),
            ),
        );
        assert_ok(&target);
        assert_ok(&handle(&mut core, &select(1, "t_selected")));

        let overflow = handle(
            &mut core,
            &snapshot(
                1,
                "new",
                "t_target",
                1,
                true,
                json!([msg("", "A", "new", 1)]),
            ),
        );
        assert_ok(&overflow);
        assert_eq!(overflow["evictedSourceIds"], json!(["target"]));
        assert_eq!(overflow["evictedThreadIds"], json!([]));
        assert!(core.threads.contains_key("t_target"));
        assert!(core.sources.contains_key("new"));
        assert!(!core.sources.contains_key("target"));
    }

    #[test]
    fn malformed_and_invalid_events_are_rejected_without_state_change() {
        let mut core = Core::new();
        let baseline = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 1, true, json!([msg("a", "A", "hello", 1)])),
        );
        assert_ok(&baseline);
        let sequence = core.sequence;

        let long_id = "x".repeat(MAX_ID_CHARS + 1);
        let long_id_event = json!({
            "type": "snapshot",
            "session": 1,
            "sourceId": long_id,
            "threadId": "t1",
            "title": "T",
            "context": "C",
            "revision": 2,
            "baseline": false,
            "replyAvailable": true,
            "contentAvailable": true,
            "messages": [],
        })
        .to_string();

        let cases = [
            ("not json".to_string(), "malformed_json"),
            ("[]".to_string(), "invalid_event"),
            (
                r#"{"type":"snapshot","session":1}"#.to_string(),
                "invalid_event",
            ),
            (
                r#"{"type":"unknown","session":1}"#.to_string(),
                "unknown_type",
            ),
            (
                r#"{"type":"snapshot","session":"1"}"#.to_string(),
                "invalid_event",
            ),
            (
                r#"{"type":"snapshot","session":1,"sourceId":"s1","threadId":"t1","title":"T","context":"C","revision":2,"baseline":false,"replyAvailable":true,"contentAvailable":true}"#.to_string(),
                "invalid_event",
            ),
            (
                r#"{"type":"snapshot","session":1,"sourceId":"s1","threadId":"t1","title":"T","context":"C","revision":2,"baseline":false,"replyAvailable":true,"contentAvailable":true,"messages":[{"sender":"A","text":"hi"}]}"#.to_string(),
                "invalid_event",
            ),
            (
                r#"{"type":"snapshot","session":1,"sourceId":"s1","threadId":"t1","title":"T","context":"C","revision":2,"baseline":false,"replyAvailable":true,"contentAvailable":true,"messages":[{"sender":"A","text":"hi","timestamp":"1"}]}"#.to_string(),
                "invalid_event",
            ),
            (
                r#"{"type":"snapshot","session":1,"sourceId":"","threadId":"t1","title":"T","context":"C","revision":2,"baseline":false,"replyAvailable":true,"contentAvailable":true,"messages":[]}"#.to_string(),
                "empty_source_id",
            ),
            (
                r#"{"type":"snapshot","session":1,"sourceId":"s1","threadId":"","title":"T","context":"C","revision":2,"baseline":false,"replyAvailable":true,"contentAvailable":true,"messages":[]}"#.to_string(),
                "empty_thread_id",
            ),
            (long_id_event, "id_too_long"),
            (
                r#"{"type":"remove","session":1}"#.to_string(),
                "invalid_event",
            ),
            (
                r#"{"type":"select","session":1}"#.to_string(),
                "invalid_event",
            ),
            (
                r#"{"type":"visibility","session":1}"#.to_string(),
                "invalid_event",
            ),
            (
                r#"{"type":"capability","session":1,"sourceId":"s1","revision":2,"replyAvailable":false}"#.to_string(),
                "invalid_event",
            ),
        ];

        for (input, code) in cases {
            let output = handle(&mut core, &input);
            assert_error(&output, code);
            assert_eq!(core.sequence, sequence, "sequence changed for {input}");
            assert_eq!(core.threads.len(), 1);
            assert_eq!(core.threads["t1"].messages.len(), 1);
            assert_eq!(core.threads["t1"].unread, 0);
        }

        let huge = " ".repeat(MAX_INPUT_BYTES + 1);
        let too_large = handle(&mut core, &huge);
        assert_error(&too_large, "input_too_large");
        assert_eq!(core.sequence, sequence);

        let extra_fields = handle(
            &mut core,
            &json!({
                "type": "snapshot",
                "session": 1,
                "sourceId": "s2",
                "threadId": "t2",
                "title": "T",
                "context": "C",
                "revision": 1,
                "baseline": true,
                "replyAvailable": true,
                "contentAvailable": true,
                "messages": [],
                "extra": "ignored",
            })
            .to_string(),
        );
        assert_ok(&extra_fields);
        assert_eq!(core.threads.len(), 2);
    }

    #[test]
    fn select_unknown_thread_sets_selection() {
        let mut core = Core::new();
        let selected = handle(&mut core, &select(1, "t1"));
        assert_ok(&selected);
        assert_eq!(selected["selectedThreadId"], "t1");
        assert_eq!(selected["changedThreads"], json!([]));

        let snapshot_output = handle(
            &mut core,
            &snapshot(1, "s1", "t1", 1, false, json!([msg("a", "A", "one", 1)])),
        );
        assert_ok(&snapshot_output);
        assert_eq!(snapshot_output["unreadTotal"], 1);

        let visible = handle(&mut core, &visibility(1, true));
        assert_ok(&visible);
        assert_eq!(visible["unreadTotal"], 0);
    }

    fn synthetic_events() -> Vec<String> {
        let mut events = Vec::new();
        let mut session = 1u64;
        for index in 0..1000usize {
            let source_id = format!("s{:02}", index % 20);
            let thread_id = format!("t{:02}", index % 20);
            match index % 11 {
                0 => {
                    session += 1;
                    events.push(reset(session));
                }
                1 => events.push(remove(session, &source_id)),
                2 => events.push(select(session, &thread_id)),
                3 => events.push(seen(session, &thread_id)),
                4 => events.push(visibility(session, index % 2 == 0)),
                5 => events.push(capability(
                    session,
                    &source_id,
                    (index / 11) as u64 + 1,
                    index % 2 == 0,
                    true,
                )),
                _ => {
                    let base = index / 100;
                    let count = (index / 20) % 5 + 1;
                    let messages: Vec<Value> = (0..count)
                        .map(|offset| {
                            msg(
                                "",
                                "A",
                                &format!("m{base}-{offset}"),
                                (base * 100 + offset) as i64,
                            )
                        })
                        .collect();
                    events.push(snapshot(
                        session,
                        &source_id,
                        &thread_id,
                        (index / 11) as u64 + 1,
                        index % 13 == 0,
                        json!(messages),
                    ));
                }
            }
        }
        events
    }

    #[test]
    fn high_volume_sequence_stays_bounded_and_deterministic() {
        let events = synthetic_events();
        let run = || -> Vec<String> {
            let mut core = Core::new();
            let mut outputs = Vec::with_capacity(events.len());
            for event in &events {
                let output = core.handle(event).expect("handle returns JSON");
                let value: Value = serde_json::from_str(&output).expect("valid JSON");
                assert!(value["ok"].is_boolean());
                assert!(core.threads.len() <= MAX_THREADS);
                assert!(core.sources.len() <= MAX_SOURCES);
                assert!(core.total_rows() <= MAX_ROWS_TOTAL);
                assert!(core.total_text_bytes() <= MAX_TOTAL_TEXT_BYTES);
                for thread in core.threads.values() {
                    assert!(thread.messages.len() <= MAX_ROWS_PER_THREAD);
                }
                assert_eq!(
                    core.unread_total(),
                    core.threads
                        .values()
                        .fold(0u64, |total, thread| total.saturating_add(thread.unread))
                );
                outputs.push(output);
            }
            outputs
        };

        let first = run();
        let second = run();
        assert_eq!(first.len(), 1000);
        assert_eq!(first, second);
    }
}
