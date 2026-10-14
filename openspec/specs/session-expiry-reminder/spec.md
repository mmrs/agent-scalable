# session-expiry-reminder Specification

## Purpose
The broker session ends a fixed time after sign-in, and only the user may sign in again. This
capability estimates when the current session ends, reminds the user ahead of it, and says when it
has ended, so a lapse never goes unnoticed. It never signs in, signs out or extends a session.

## Requirements

### Requirement: The end of a session is estimated from when it was first seen

The agent SHALL recognise a session by a one-way fingerprint of the session identifier the CLI
records. It SHALL record the instant it first observes each fingerprint, and the record SHALL
survive a restart. The expected end of a session SHALL be that instant plus the configured session
lifetime.

The fingerprint SHALL NOT allow the identifier, or any token, to be recovered. No token, claim
value or other content of the session file SHALL be stored, logged or sent.

#### Scenario: A new sign-in is recognised

- **WHEN** the session file holds a session whose fingerprint has no record
- **THEN** the agent records the current instant against that fingerprint, and the session's
  expected end is that instant plus the configured lifetime

#### Scenario: A restart does not reset the clock

- **WHEN** the agent restarts while the same session is in use
- **THEN** the expected end is still computed from the instant first recorded, not from the restart

#### Scenario: Nothing readable is a fact, not an error

- **WHEN** the session file is absent, unreadable, malformed, or holds no session identifier
- **THEN** the agent treats it as "no session" and records nothing

### Requirement: The user is reminded once before a session ends

When the current instant is within the configured lead time of a session's expected end, the
agent SHALL push one reminder for that session to the user's Telegram chat. The reminder SHALL
state the expected end in the configured local zone, make clear that it is an estimate, and give
the sign-in command `sc login --local-read-only`. It SHALL NOT carry the session or agent mode
stamp, which recurring pushed alerts do not carry.

A session SHALL receive at most one reminder, across restarts.

#### Scenario: Reminder within the lead time

- **WHEN** a session's expected end is less than the lead time away and it has had no reminder
- **THEN** one reminder is pushed naming the expected end and the sign-in command, and the session
  is marked as reminded

#### Scenario: No repeat

- **WHEN** a session has already been reminded, including before a restart
- **THEN** no further reminder is pushed for it

#### Scenario: Signing in early ends the countdown

- **WHEN** the user signs in again before the expected end, so a new session appears
- **THEN** the new session starts its own countdown from that sign-in, and no reminder or ended
  notice is pushed for the session it replaced

### Requirement: The user is told once when a session has ended

When a session has been observed and the session file then holds no session, the agent SHALL push
one notice that the session has ended, giving the sign-in command. It SHALL push at most one such
notice until a session is observed again.

#### Scenario: The session lapses

- **WHEN** a session was observed and the session file no longer holds one
- **THEN** one notice is pushed saying the session has ended and naming the sign-in command

#### Scenario: No session at start-up

- **WHEN** the agent starts and no session has ever been observed in this process or recorded
- **THEN** no ended notice is pushed, because nothing was seen to end

### Requirement: The reminder and the ended notice never act on the session

The reminder and the ended notice SHALL only observe the session file and send messages. They
SHALL NOT run any CLI command, sign in, sign out, or refresh a session. Both SHALL invite the user
to reply `/login`, and SHALL name the sign-in command as text for the user to run.

#### Scenario: A reminder is due

- **WHEN** a reminder or an ended notice is pushed
- **THEN** no CLI process is started as a result

### Requirement: The user can sign in from the chat with /login

When the authorised chat sends exactly `/login`, the bot SHALL start the read-only sign-in itself,
without involving the chat model, and SHALL reply with the link and code the CLI printed. Only one
sign-in SHALL run at a time. Text that merely mentions `/login` SHALL be answered as a question.
A message from any other chat SHALL start nothing.

When the sign-in finishes, the bot SHALL check the session afresh, not from a cache. On READ-ONLY
it SHALL confirm that, with the date the next sign-in is expected to be due. On any other mode it
SHALL report the mode and do nothing further. A timeout or a failed exit SHALL be reported as
"nothing changed", inviting `/login` again.

#### Scenario: The user replies /login

- **WHEN** the authorised chat sends `/login`
- **THEN** the read-only sign-in starts, the reply carries its link and code, and no model is
  asked anything

#### Scenario: The sign-in completes read-only

- **WHEN** the user finishes the sign-in in the browser and the session reads READ-ONLY
- **THEN** the chat is told it is signed in read-only, with the next due date

#### Scenario: Someone else sends /login

- **WHEN** a chat other than the authorised one sends `/login`
- **THEN** no sign-in starts

### Requirement: Every window is configured

The session lifetime, the reminder lead time and the observation interval SHALL be configuration
values. A missing value SHALL stop start-up, naming the key.

#### Scenario: A key is missing

- **WHEN** the lifetime, the lead time or the interval is absent from configuration
- **THEN** the agent does not start, and the failure names the missing key
