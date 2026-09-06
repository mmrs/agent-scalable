# Chat continuity

## Purpose

Lets a Telegram follow-up be answered by the conversation it belongs to: a question
arriving soon after the last answer resumes that session, a later one starts fresh, and a
failed resume silently degrades to today's stateless behaviour.

## Requirements

### Requirement: A question within the window resumes the conversation

When a question arrives within the configured window of the previous exchange's
completion, the backend SHALL answer it in the stored session, so the model sees the
prior turns of the conversation. When it arrives after the window, the backend SHALL
start a fresh session. The window is the entire session policy: no turn count, phrasing,
or content SHALL end a session early or extend one past the window.

#### Scenario: A follow-up is understood in context

- **WHEN** the user asks "what about the second one?" three minutes after an answer
  listing several holdings
- **THEN** the reply addresses the second item from that answer, in the same session

#### Scenario: A question after the window starts clean

- **WHEN** the next question arrives later than the window after the last completion
- **THEN** it is answered in a fresh session carrying no prior conversation

### Requirement: The window is measured from delivery, not from the question

The freshness comparison SHALL use the moment the previous exchange's answer was
delivered — not the moment its question arrived, so a long-running answer does not
consume the window before the user has seen it. An answer the user saw none of SHALL NOT
advance the conversation; one they saw any part of SHALL, since their follow-up will be
about the turn on their screen. A stored completion time in the future SHALL never
qualify as inside any window.

#### Scenario: A slow answer does not eat the window

- **WHEN** an answer takes several minutes to produce and the user replies shortly after
  receiving it
- **THEN** the reply resumes the session, even though the original question is older than
  the window

#### Scenario: An undelivered answer is not continued from

- **WHEN** an answer is produced but every delivery attempt fails, and the user re-asks
- **THEN** the re-ask resumes the conversation as it stood before the lost answer, never
  a session containing a turn the user did not see

### Requirement: A failed resume degrades silently to a fresh session

When the CLI refuses to resume the stored session — the conversation no longer exists —
the backend SHALL answer the same question in a fresh session, and the refused pointer
SHALL be forgotten at once, so no later question pays the refusal again. The user SHALL
still receive an answer, and no reply SHALL mention the failed resume; the audit record
SHALL mark the exchange degraded, so lost continuity stays visible in the evidence
layer. A failure the CLI reports inside its output envelope SHALL be treated as a
failure, never delivered as the answer.
A failure unrelated to resuming — a rate limit, an expired login, a timeout — SHALL be
final on the first attempt: it fails identically fresh, so retrying it only doubles the
cost and the wait. Tokens burned by a failed run SHALL still be recorded.

#### Scenario: A pruned session is not the user's problem

- **WHEN** the stored session id no longer resolves and a question arrives inside the
  window
- **THEN** the question is answered fresh, the reply carries no trace of the failure, and
  the audit record marks the exchange degraded

#### Scenario: A rate limit is not mistaken for a refused resume

- **WHEN** a resumed run fails with an error the CLI would also produce fresh
- **THEN** that failure is reported after one attempt, with no second run

### Requirement: Continuity state is persisted and configuration is validated

The conversation pointer SHALL be persisted per chat — never as a chat-less singleton —
so continuity survives a restart and can never be shared across chats. It SHALL carry the
redaction posture it was held under: a posture change severs the conversation, since a
transcript written under the old posture cannot be retracted. An answer with no resume id
— including an empty answer — SHALL NOT advance the conversation. The window SHALL be
configured with no default in code; a configuration missing it SHALL fail startup naming
the property.

#### Scenario: A restart inside the window keeps the conversation

- **WHEN** the server restarts between an answer and a follow-up inside the window
- **THEN** the follow-up resumes the persisted session

#### Scenario: A missing window refuses to start

- **WHEN** `agent.chat.session-window` is absent from configuration
- **THEN** startup fails naming the property

#### Scenario: Enabling redaction severs the conversation

- **WHEN** a conversation was held with redaction off, and the next question arrives
  after redaction was switched on
- **THEN** the question starts fresh — the unredacted transcript is not resumed

### Requirement: A resumed invocation keeps the safety surface

A resumed invocation SHALL carry exactly the same standing prompt, model, credentials and
constructed environment as a fresh one. Resume SHALL NOT widen what the chat backend may
do.

What a resumed invocation can reach is decided by the environment the agent constructs
and by what the server advertises — neither of which resuming changes. A CLI whose resume
mechanism restores its own prior settings SHALL therefore be unable to restore a wider
surface than a fresh invocation has: the broker executable stays unreachable, the
database credential stays read-only, and no session-ending tool exists to reach.

The mechanism by which a conversation is resumed is the backend's own and differs between
CLIs. A backend that cannot resume SHALL answer fresh and declare the inability, rather
than resuming by any route that changes what the child may reach.

#### Scenario: The allow-list applies to resumed sessions

- **WHEN** a question is answered via resume
- **THEN** the invocation carries the same standing prompt, model, credentials and
  environment as a fresh invocation

#### Scenario: A resumed session reaches no more than a fresh one

- **WHEN** a resumed invocation attempts the broker executable or a database write
- **THEN** it fails exactly as it would in a fresh invocation
