# Code conventions

The rules this codebase is written to. They are here so they do not have to be repeated in
review, and so an agent working in this repository can pick them up without being told again.

Where an existing class does not follow one of these, it is a defect to be refactored, not a
precedent. `docs/contributing.md` covers process; this file covers shape.

---

## 1. Layers are named after what they are

Every class in a layer carries that layer's suffix, and lives in that layer's package.

| Layer | Package | Suffix | Example |
| --- | --- | --- | --- |
| Entity — a stored document | `<domain>/entity/` | `*Entity` | `config/entity/InstrumentEntity` |
| Repository — data access | `<domain>/repository/` | `*Repository` | `config/repository/InstrumentRepository` |
| Service — behaviour | `<domain>/service/` | `*Service` | `config/service/InstrumentTableService` |

No exceptions for classes that feel like something else. A class that reads two sources and
caches the result is a service; a class that talks to a collection is a repository. If a name
reads awkwardly with the suffix, the class is probably doing two things.

MCP tool classes (`mcp/*Tools`) are the transport surface, not a layer, and keep their name.
Configuration classes keep `*Configuration`. Mongock change units keep `M00N<Subject>`.

## 2. Data access uses Spring Data, not hand-written queries

A collection gets a `MongoRepository` interface. Find, list, insert, delete and save come from
the framework; nothing hand-writes them.

```java
public interface InstrumentDocumentRepository extends MongoRepository<InstrumentEntity, String> {
}
```

Where the application must also run with **no database** — a supported mode here, see
`docs/architecture.md` — the rest of the code depends on a narrow port (`InstrumentRepository`)
with a Mongo adapter and an in-memory one. Two reasons that port exists, and no others count:
starting without a database, and test doubles, since `MongoRepository` is a twenty-method
interface no hand-written fake can implement.

Prefer **saving an entity** over composing an `Update`. An update document skips both the
`@Version` check and the auditing callback, so an entity carrying those annotations would have
them as decoration.

## 3. Timestamps are annotations, not machinery

`@CreatedDate` and `@LastModifiedDate` on the entity. No `AuditorAware`, no `ThreadLocal` carrying
"who is writing", no configuration class whose job is to fill in a field.

**For MongoDB the annotations do nothing on their own.** Unlike JPA, Boot does not enable Mongo
auditing by default: without `@EnableMongoAuditing` in the context no `AuditingEntityCallback` is
registered and the fields stay null forever, which looks exactly like a row nothing has written to.
`MongoAuditingConfiguration` is that annotation and nothing else. Two further traps worth knowing:
the callback fires on `save` and never on an `Update`, and a repository built by hand from
`new MongoRepositoryFactory(template)` in a test does not register the callbacks at all — so a
timestamp assertion has to run in a real context.

Where the *source* of a change matters, it is passed explicitly as a value — a `by` field on the
change record — so it travels with the write instead of being ambient.

## 4. Library calls, not hand-rolled checks

Use what the framework already ships:

| Instead of | Use |
| --- | --- |
| `s == null \|\| s.isBlank()` | `StringUtils.hasText(s)` |
| `c == null \|\| c.isEmpty()` | `CollectionUtils.isEmpty(c)` |
| `x == null` in a condition | `Objects.isNull(x)` / `Objects.nonNull(x)` |
| a hand-written null-safe compare | `ObjectUtils` |

These are `org.springframework.util.*` and `java.util.Objects`. Apache Commons
(`commons-lang3`, `commons-io`) is **not** a dependency; add it to `pom.xml` deliberately if a
specific API is wanted, rather than reimplementing it locally.

## 5. Import types; do not write packages inline

`capital.scalable.agent.engine.service.WatchBand` in a signature is noise, and it hides the
shape of a method behind its own length. Import the type and use its simple name.

```java
// no
capital.scalable.agent.config.InstrumentSettings instruments

// yes — with `import capital.scalable.agent.config.InstrumentSettings;`
InstrumentSettings instruments
```

The one legitimate use is a genuine name clash inside one file, and then only for the loser.

Imports are grouped, blank line between groups, in this order: `java.*` / `jakarta.*`, then
third-party (Lombok, Jackson, JUnit, AssertJ, MongoDB), then `capital.scalable.*`, then
`org.springframework.*`, then `static` imports last.

## 6. Javadoc is the exception

There is too much prose in this repository per line of Java, and it is being cut.

Write Javadoc only where the code cannot say it itself:

- an invariant that is not visible from the signature,
- a rejected alternative that would look correct to the next reader,
- a safety rule, or a consequence that is expensive to rediscover.

Then keep it to a line or two. Do **not** write doc that restates a method name, narrates how a
bug was found, or explains at paragraph length what one `if` does. A comment earns its place by
saying something the reader could not have worked out.

## 7. Configuration is the source of every tunable

No threshold, window or cooldown is a literal in code — `agent.*` in `application.yaml`, bound
through `AgentProperties`, enforced by `ThresholdsAreNeverHardcodedTest`. A `@Value` with no
default is preferred over one with a default, so a missing key fails at startup and names itself.

## 8. Tests

Hand-written fakes over mocking frameworks — the suite has no Mockito usage and should not gain
any. A fake that can be made to fail on demand (`FailableStore`) is how the failure paths get
covered.

Every guard test proves it can fail. A scan asserts it found something, a regex asserts it
matches a real example, and a rule that permits an empty result says so explicitly. A check that
passes vacuously is worse than no check, because it reads like the strongest kind.

The suite runs with no broker and no database:

```bash
./mvnw test
```

On Windows, twelve tests fail for environmental reasons and always have:
`ScClientLivePathTest` and `ClaudeBackendTest` need POSIX file permissions and `/bin/sh`,
`SessionTerminatorProcessTest` needs `/bin/echo`, and `ReportArchiveFixtureRootTest` asserts
POSIX absolute-path semantics. They are not regressions.

---

## Safety rules override all of this

`CLAUDE.md` states four absolute rules — never trade, never log in, never invent a number, never
change safety settings. Nothing in this file licenses touching what those protect. A refactor
that would make the safety perimeter less enforceable is not a refactor worth having.
