# console-login Specification

## Purpose
Signs the user in to the console without a password: a one-time code sent to their email or their
Telegram chat proves who they are, and nobody else can obtain one. Rate limits keep internet
scanners from turning the sign-in page into an attack surface.

## Requirements

### Requirement: Only the configured address can sign in

The console SHALL accept exactly one email address, taken from configuration that is kept out of
version control. When none is configured, the console SHALL refuse every sign-in and say so in its
log. It SHALL never fall back to open access. A request for a code SHALL get the same response,
after a comparable delay, whether or not the address is the configured one. Only the configured
address SHALL ever be sent a code.

#### Scenario: The configured address gets a code

- **WHEN** a code is requested for the configured address
- **THEN** a code is sent to it, and the page says to check the email

#### Scenario: Any other address gets the same page and no email

- **WHEN** a code is requested for any other address
- **THEN** the response is the same page, and no email or Telegram message is sent

#### Scenario: No configured address means no sign-in

- **WHEN** the configured address is empty
- **THEN** every sign-in is refused, and the console never serves a page without a session

### Requirement: Codes go by email, or by Telegram as a fallback

A code SHALL be deliverable by email to the configured address, and on request by Telegram to the
authorised chat instead. The Telegram code SHALL be sent by the application's own code path, never
by the chat model. Every request for a code SHALL be answered with the same page, with no database write or
send before the answer for any address, so neither the page nor a database's timing names the
configured address; a send that
fails SHALL be logged, and the code page SHALL say to ask again if nothing arrives. A code SHALL NOT
be written to a log.

#### Scenario: Email delivery

- **WHEN** the user asks for a code by email
- **THEN** the email carries the code and a sign-in link, and nothing in the log contains the code

#### Scenario: Telegram fallback

- **WHEN** the user asks for a code by Telegram
- **THEN** the authorised chat receives the code, and no other chat does

#### Scenario: A failed send names no address

- **WHEN** the mail server refuses the message
- **THEN** the page answers exactly as for any other address, the failure is logged, and the code
  page says to ask again or use the other channel if nothing arrives

### Requirement: A code is short-lived, single-use and attempt-limited

A code SHALL expire after a configured time, SHALL work at most once, and SHALL stop working after a
configured number of wrong attempts. Issuing a new code SHALL invalidate the previous one. Codes
SHALL be stored only as hashes.

#### Scenario: A correct code signs in once

- **WHEN** the user enters a valid code
- **THEN** a session starts, and the same code entered again is refused

#### Scenario: An expired code is refused

- **WHEN** a code is entered after it expires
- **THEN** it is refused, and no session starts

#### Scenario: Too many wrong attempts kill the code

- **WHEN** wrong codes are entered up to the attempt limit
- **THEN** the issued code no longer works, even if entered correctly afterwards

### Requirement: Requests are rate-limited

The console SHALL limit how many codes may be issued per hour, and how many sign-in requests one
client may make in a configured window. A limited request SHALL be refused without sending
anything. The client SHALL be identified by the forwarded client address only when the request came
from the local proxy. A forwarded address sent by anyone else SHALL be ignored.

#### Scenario: The inbox cannot be flooded

- **WHEN** codes are requested for the configured address beyond the hourly limit
- **THEN** no further code is sent until the window passes, the page answers as for any address,
  and the owner is told on Telegram, at most once an hour, that the codes are spent

#### Scenario: A forged forwarded address does not dodge the limit

- **WHEN** a client sends its own `X-Forwarded-For` header to appear as many clients
- **THEN** its requests are still counted against the address the local proxy reported

### Requirement: Sessions are secure and survive a deploy

A session cookie SHALL be HttpOnly, Secure and SameSite=Lax. A session SHALL end after a configured
idle time and after a configured absolute lifetime, whichever comes first. Sessions SHALL survive an
application restart. Signing in SHALL start a new session id. Every state-changing form SHALL carry
CSRF protection.

#### Scenario: A deploy does not sign the user out

- **WHEN** the application restarts while a session is within its lifetime
- **THEN** the next request continues the same session

#### Scenario: An idle session ends

- **WHEN** a session goes unused for longer than the idle time
- **THEN** the next request is sent to sign-in
