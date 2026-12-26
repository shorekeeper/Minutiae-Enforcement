<p align="center">
  <img src="assets/me_logo.svg" alt="ME" width="860">
</p>


<h1 align="center">Minutiae Enforcement</h1>

<p align="center">
  <strong>Paper 1.21.4</strong> | <strong>Java 21</strong> | <strong>SQLite or MySQL</strong> | <strong>Schema 25</strong> | <strong>Version 0.1.0</strong>
</p>

Minutiae Enforcement is a moderation plugin for Paper that treats a sanction as a recorded legal act. A sanction cites a rule, counts toward precedent, and has a lifecycle: it can be deferred, signed by a second staff member, appealed, amended, joined to a case, vacated, pardoned or served out. Each of these is a distinct state in the database with its own effect on later sanctions.

The plugin has four parts. A command grammar issues sanctions through a resolver that checks every invariant before anything is written. A Bayesian record-linkage model scores each login against the stored signals of banned accounts. A statically typed language, ALAM, defines automata that issue sanctions through the same resolver as a manual command. A registry-style web panel projects the store as a tree.

## Features

- **Sanctions:** seven measures ordered by severity, rule-scoped precedent, escalation ladders, warn-first quotas, minimum terms, probation, stays, suspended sentences, consecutive terms and provisional holds.
- **Command grammar:** one order-free specification of target, layout, annotations and overrides, with context-sensitive tab completion and a dry-run mode.
- **Layouts:** named presets with single inheritance, validated against the rule registry and the temporal class of their measure.
- **Procedure:** second signature for the heaviest sanctions, refusal of a repeated sanction under one rule, stated grounds for a term outside the layout guideline, limitation periods per rule.
- **Lifting:** three lift kinds with different precedent effect, chain and bulk lifts, reinstatement, and automatic advance of terms that waited behind a lifted one.
- **Appeals:** bounded rounds, retry interval, three recusals, final denial and reopening.
- **Evidence:** links attached to a sanction, removal by authorship and rank, removal marks instead of deletion, restoration, and a console-only purge.
- **Court of record:** an audit trail, a decision trace per sanction, a revision per amendment, chat transcripts and case notes.
- **Behavioural measures:** mute, quarantine, ghost, rubberband and covert shadow, held as a bitmask with per-constraint expiry.
- **Fingerprinting:** Fellegi-Sunter scoring over eleven signal types, learned reliabilities, temporal decay, dependence gating, session correlation and two-phase account clustering.
- **ALAM:** a compiled definition language with templates, matrices and automata, verified against rules, layouts, annotation relationships and the grants of the system actor before any rule is armed.
- **Dispatch:** twelve event kinds, four trigger forms, per-automaton throttle and breaker, standards of proof, staff immunity and state-free simulation.
- **Web panel:** a read projection in five hives, session-based access, scoped write authority and localised captions.
- **Network:** cross-server kick and behaviour synchronisation through the shared database.
- **Localisation:** English and Russian bundles, per-recipient rendering, grammatical rank forms and localised durations.

No sanction is applied on an evasion flag by itself; an automaton has to request one, and it is held to a standard of proof. Radio silence on a storage fault is permissive: a failed ban lookup at pre-login admits the player. Scan of a remote address for open proxies, interoperability with other ban plugins and import of their data are not implemented.

## Requirements and installation

| Component | Use |
|---|---|
| Paper 1.21.4 | Brigadier command registration, Adventure components, asynchronous chat and pre-login events |
| Java 21 | Records, sealed interfaces, pattern matching, virtual threads |
| SQLite | Embedded; the driver is shaded into the jar |
| MySQL or MariaDB | Optional; needs `com.mysql:mysql-connector-j` on the runtime classpath |

1. Place the jar in `plugins/` and start the server once. The data folder receives `config.yml`, `rules.yml`, `layouts.yml`, the language bundles under `lang/`, an empty `alam/` directory, `minutiae.db` and a `server-id` file.
2. Edit `rules.yml`. A malformed identifier or an empty description aborts the boot: everything downstream validates against the rule registry.
3. Edit `layouts.yml`. A defective layout is reported and disabled; the others load.
4. Review the `web` section before the first public start. The shipped file serves the panel on loopback with placeholder tokens.
5. Read the boot log once. Every rejected definition is reported with its reason.

## Architecture

Boot is an ordered sequence of stages. Each stage builds its components from services already published in an explicit container and publishes its own. There is no reflection and no classpath scanning; a stage that asks for a service not yet published fails by name.

```text
config -> async -> messages -> storage -> rules -> annotations -> lang -> layouts
       -> fingerprint -> behaviour -> notify -> maintenance -> network -> enforce
       -> dispatch -> web -> commands -> ready
```

A failed stage aborts the sequence, shuts the booted components down in reverse order and disables the plugin.

### Threads

| Thread | Work |
|---|---|
| Server main thread | Entity and permission access, replies, kicks, concealment, reload, the maintenance sweep |
| Virtual-thread executor | Every storage operation; concurrency is bounded by the connection pool |
| Asynchronous chat thread | Chat capture, mute and shadow handling, dispatch of chat events |
| Pre-login thread | The access guard and the evasion assessment, each under a fixed timeout |
| Scheduler threads | Review, second-signature and directive polls |
| Web request threads | One virtual thread per request |

The main thread performs no blocking I/O. Storage returns `CompletableFuture`; results that touch entities are marshalled back to the main thread. State reached from several threads is a concurrent map, a monitor on the state object, or an immutable snapshot published through one volatile field.

Hot paths are guarded. The movement listener returns after one map-emptiness check when no behavioural sanction exists, and ignores a move that stays inside one block. Each activity listener of the dispatch layer returns before building any fact when no rule is bound to its event kind.

### Reload

`/me-ban reload` re-reads `config.yml` and reloads, in this order: policy settings, messages, rules, the annotation matrix, ALAM units, layouts, dispatch bindings and the fingerprint model. Each component swaps its published state by one assignment; a component that fails keeps its previous state.

The policy sections `alam`, `standards`, `appeals`, `provisional`, `double-jeopardy`, `cosign`, `escalation` and `broadcast` live in one snapshot. Readers take a supplier and read it at the moment of use, so a reload reaches them without rebuilding them. Runtime arming decisions, breaker state and throttle history survive a reload.

Storage, the web panel, notification channels, ranks, behaviour settings, chat capture, network settings and the fingerprint configuration are read at boot and need a restart.

## Measures, rules and layouts

### Measures

| Measure | Severity | Temporal class | Effect |
|---|---:|---|---|
| `WARN` | 0 | instantaneous | Message to the subject; counts toward the warn-first quota |
| `CENSURE` | 1 | instantaneous | Recorded reprimand that stays a sanction in precedent |
| `MUTE` | 2 | temporal | Chat and configured commands suppressed |
| `KICK` | 3 | instantaneous | Removal from the server |
| `QUARANTINE` | 4 | temporal | Confinement within a radius of an anchor |
| `SUSPENSION` | 5 | temporal | Connection refused for the term |
| `CUSTODY` | 6 | permanent | Connection refused without an end |

The temporal class is an invariant. An instantaneous measure takes no duration, a temporal one requires it, and the permanent one fixes it. The invariant is checked at layout load, at command resolution and at ALAM verification. Severity orders `@commute`: toward a lighter measure it needs `minutiae.commute.mitigate`, toward a harsher one `minutiae.commute.aggravate`.

### Rules

```yaml
rules:
  "P.3.2": "No destruction of structures owned by other players"
  "P.2.1": { text: "No spam or excessive message flooding in chat", limitation: 30d }
```

```text
rule-id := "P." digits { "." digits }
```

The identifier is ASCII by design; the section sign doubles as the client formatting introducer. The registry is mirrored into `rules_cache` with an FNV-1a content hash per rule, so an unedited file writes no row on reload.

A limitation period bounds two things: how far `@backdate` may reach under the rule, and the longest window over which an automaton citing the rule may accrue events.

### Layouts

A layout is a preset invoked as `::key`.

```yaml
layouts:
  _base_cheat:                 # underscore prefix: private, usable only as a parent
    rule: "P.5.1"
    annotations: [ "@evidence(required)" ]

  griefing:
    rule: "P.3.2"
    measure: SUSPENSION
    reason: "Griefing of player-owned structures"
    duration: 7d
    escalation: [ "7d", "30d", "permanent" ]
    annotations: [ "@evidence(required)", "@escalate", "@notify(staff)" ]

  cheating:
    extends: _base_cheat
    measure: CUSTODY
    reason: "Use of unauthorised client modifications"
```

Under inheritance a scalar field takes the child value when present, the escalation ladder is replaced whole, and annotations are concatenated parent first. A cycle, a missing parent and a descendant of a failed ancestor are each rejected alone. An invocable layout needs an existing rule, a measure, and a duration consistent with the temporal class.

ALAM units can stamp layouts. The file is authoritative: a stamped definition whose key is already taken is discarded, and among units the first in file-name order wins.

The declared duration and the rungs of the ladder form the guideline of a layout. An explicit `duration=` outside it is admitted only with `@depart("ground")`, and the ground is kept in the decision trace. A layout with neither sets no guideline.

### Durations

```text
duration := "permanent" | "perm" | "perma" | "forever" | segment { segment }
segment  := digits unit
unit     := "s" | "m" | "h" | "d" | "w"
```

`1d12h` is thirty-six hours. A value without a unit and a unit without a value are errors.

## Annotations

An annotation is written `@name` or `@name(params)`. Inline, `!@name` removes an annotation the layout supplied. The catalogue is defined in code and capped at 64 entries, so a set of annotations is one 64-bit mask.

Three relationships are compiled from the `annotations` section of `config.yml` into arrays of masks:

- **implies:** the transitive closure of each annotation is computed once at load.
- **conflicts:** a symmetric pair that may not co-occur.
- **requires:** a companion that must be present, checked on the implication-expanded set.

The shipped relationships are `shadow` implies `silent`, and `backdate` requires `evidence`. `@waive(name)` satisfies a requirement without its companion.

| Annotation | Parameter | Scope | Effect |
|---|---|---|---|
| `@shadow` | none | both | Covert isolation; the sanction is not announced and not shown at the door |
| `@ghost` | none | both | Hidden from others, interactions voided |
| `@rubberband` | none | both | Movement beyond the leash is reverted |
| `@silent` | none | both | No public announcement |
| `@evidence` | empty, `required`, or `url=`, `type=` | both | Demands or states an evidence link |
| `@notify` | channel names | both | Sends a summary to notification channels |
| `@warn-first` | positive integer | both | The measure applies only after that many warnings |
| `@escalate` | none | both | Engages the layout ladder |
| `@appeal` | `on` or `off` | both | Appealability |
| `@decay` | duration | both | The sanction leaves precedent after the span |
| `@tariff` | duration | both | Minimum term; temporal measures only |
| `@probation` | duration | both | A repeat offence within the span is aggravated |
| `@suspended` | duration | both | Recorded out of force until a further sanction under the same rule |
| `@consecutive` | none | both | The term follows the running term of the same measure |
| `@transcript` | none | both | Persists the subject's recent chat |
| `@expunge` | duration | both | Hides the record from the docket after the span |
| `@review` | duration | both | Schedules a staff review |
| `@measure` | measure | inline | Measure of a sanction without a layout |
| `@commute` | measure | inline | Replaces the measure of a layout |
| `@count` | rule id | inline | Cites a further rule |
| `@remand` | none | inline | Provisional hold as a quarantine; combines with no measure |
| `@amend` | sanction id | inline | Changes an existing sanction |
| `@weave` | `#id` | inline | Joins the sanction under an existing case |
| `@stay` | duration | inline | Defers activation; any later sanction of the subject activates it |
| `@backdate` | duration | inline | Moves the issue time into the past |
| `@depart` | text | inline | Ground for a term outside the layout guideline |
| `@as` | staff name | inline | Attribution shown to players |
| `@now` | none | inline | Bypasses the warn-first gate |
| `@dry-run` | none | inline | Resolves and reports, writes nothing |
| `@link`, `@reason`, `@note` | text | inline | External reference, reason, internal case note |
| `@waive` | annotation name | inline | Waives a companion requirement |

Each annotation is gated by `minutiae.annotation.<name>`. `@waive` and `@amend` additionally need `minutiae.waive` and `minutiae.amend`.

## The `/enforce` grammar

```text
spec       := { token }
token      := "::" key                          layout selector, at most one
            | [ "!" ] "@" name [ "(" params ")" ]
            | key "=" value                     override: duration, reason
            | target                            exactly one
params     := item { "," item }
item       := identifier "=" value | value
value      := '"' text '"' | bare
```

Tokens are told apart by shape, so their order is free. The tokeniser respects double quotes and parenthesis nesting: `@notify(staff, audit)` is one token, and `reason="grief at spawn, twice"` keeps its comma.

```text
/enforce Notch ::griefing
/enforce Notch ::griefing duration=14d @depart("third structure this week")
/enforce Notch @measure(MUTE) duration=3h @transcript
/enforce Notch ::toxic !@warn-first @now
/enforce Notch ::griefing @count(P.4.1) @weave(#118)
/enforce Notch ::cheating @evidence(url="https://example.org/clip", type=video)
/enforce Notch @amend(42) duration=30d reason="corrected after review"
/enforce Notch @remand
/enforce Notch ::griefing @dry-run
```

### Resolution

The resolver is pure: it performs no I/O and nothing is persisted until it succeeds.

1. Bind the layout.
2. Split directives (`measure`, `commute`, `count`, `remand`, `waive`, `amend`) from behavioural annotations.
3. Merge: layout annotations, plus inline additions, minus negations.
4. Check the permission of every effective annotation.
5. Expand the mask by implication and check conflicts and requirements.
6. Resolve the measure, gating a commutation by its direction.
7. Resolve the duration against the temporal class.
8. Derive the primary rule (the layout rule, otherwise the first `@count`) and the reason (override, then `@reason`, then the layout reason, then the rule description).
9. Check the limitation period, the guideline, the evidence demand and the compatibility of deferrals.

Every refusal is a keyed, localised message naming the violation.

### Evidence demand

A sanction issued by hand must state `@evidence(url=...)` when the annotation is present inline or on the layout, or when the standard of proof of its measure reaches `standards.evidence-from`. Negating the annotation inline does not lift the demand; `@waive(evidence)` does. Automata are exempt: the event that fired one is its ground.

### Completion

Tab completion rebuilds the state of the partial specification on each keystroke and offers what is admissible next: layouts while no measure source exists, duration examples while a temporal measure lacks one, negation only for annotations of the bound layout, and recent sanction identifiers from an in-memory ring warmed at boot. Completion never reads storage.

## Issuance

An issuance resolves the target, refuses a repeat, consults precedent, computes the term, persists the record with its attachments, activates deferred sanctions, applies the mechanism and reports.

### Target

The online set and the platform's offline-player cache answer on the main thread. A miss moves to the storage scheduler: the username history, then the platform resolver. On an offline-mode server a never-seen name still denotes one account, derived from the name as typed.

### Repeated sanction

A free-standing sanction is refused while an earlier, unlifted sanction of the same subject under the same primary rule was issued within `double-jeopardy.window` (10 minutes by default). Two sanctions for one act are usually two actors reacting to the same conduct. A sanction joined with `@weave` and an amendment are deliberate continuations and are not compared. The refusal also applies to automata and to a dry run.

### Precedent

Precedent is counted per subject and rule, or over the whole joinder chain for a woven sanction. A record counts when all of the following hold:

- it is not an unconfirmed provisional hold;
- it awaits no second signature;
- it is not lifted, or it was lifted as a pardon or as time served;
- its decay time has not passed.

Warnings and other sanctions are counted separately: $n_w$ drives the warn-first gate and $n_s$ the ladder. Conduct under an unrelated rule never aggravates a sanction.

### Term

With `@warn-first(q)`, an offence with $n_w < q$ becomes a `WARN` unless `@now` is present. Otherwise, for a temporal measure with `@escalate`, a ladder $d_0,\ldots,d_{L-1}$ and no explicit `duration=`:

```math
i=\min\bigl(n_s+\sigma,\ L-1\bigr),
\qquad
\sigma=\begin{cases}1,&\text{probation active, STEP mode}\\0,&\text{otherwise}\end{cases}
```

```math
b=\begin{cases}
\operatorname{round}(\mu\,d_i),&\text{probation active, MULTIPLIER mode, } d_i \text{ finite}\\
d_i,&\text{otherwise}
\end{cases}
```

Without an engaged ladder, $b$ is the resolved duration. A minimum term $\tau$ from `@tariff` and the cap $c$ of a provisional hold then apply:

```math
d=\max(b,\tau)\quad\text{for finite } b,
\qquad
d_{\mathrm{hold}}=\min(d,c).
```

A permanent rung is neither scaled nor floored. The record is marked as escalated only when the selected rung lies past the first or was scaled.

### Start and expiry

```math
t_{\mathrm{issued}}=t_{\mathrm{now}}-\Delta_{\mathrm{backdate}},
\qquad
t_{\mathrm{start}}=\begin{cases}
t_{\mathrm{prev}},&\text{consecutive and } t_{\mathrm{prev}}>t_{\mathrm{issued}}\\
t_{\mathrm{issued}},&\text{otherwise}
\end{cases},
\qquad
t_{\mathrm{expires}}=t_{\mathrm{start}}+d.
```

$t_{\mathrm{prev}}$ is the latest expiry among the running sanctions of the same measure. A consecutive sanction is in force from issuance; only its end moves. When the term ahead of it is lifted or shortened, every waiting term of that subject and measure moves earlier by the same amount and keeps its length. A term is never moved later.

### Deferrals

- **Stay:** recorded out of force until `now + stay`. Any later sanction of the subject within the window activates it.
- **Suspended sentence:** recorded out of force. A later sanction under the same rule within the window activates it. It cannot be combined with a stay.
- **Second signature:** a sanction of a measure in `cosign.required-for` whose term never ends or reaches `cosign.term-from` imposes nothing until a staff member other than its issuer runs `/enforce cosign <id>`. The signature is a guarded update, so one of two concurrent signers succeeds. The term still runs from issuance. A sanction left unsigned for `cosign.window` is vacated under the system actor's name, and a later reinstatement does not bring it into force. The console may sign; the issuer may not.
- **Provisional hold:** `@remand` is a quarantine taken before a decision. Its term is cut to `provisional.max`, staff are notified when it lapses, and it counts toward precedent only after an amendment confirms it.

### Record

One transaction writes the sanction row and its cited provisions. The attachments follow in a fixed order: fingerprint signals (for connection-blocking measures), the case note, the stated evidence, the chat transcript, and the decision trace. The trace holds the precedent counts consulted, the probation state, the ladder rung, the base and final terms, any warn downgrade and the departure ground.

### Mechanism and report

A warning or censure is a message. A kick, suspension or custody removes an online subject. A mute or quarantine notice names the measure, the term, the reason and the case number, and says how to contest it. A shadowed sanction shows nothing. A sanction awaiting its signature, a stay and a suspended sentence apply nothing.

The issuer receives a compact line or a verbose breakdown by personal preference (`/me-ban verbose`). Measures in `broadcast.measures` are announced publicly unless the sanction is silent, shadowed, deferred or downgraded.

### Lifecycle states

| State | Meaning |
|---|---|
| `LIFTED` | Removed; the lift kind governs precedent |
| `UNSIGNED` | Awaits a second signature |
| `SUSPENDED` | Suspended sentence, not activated |
| `STAYED` | Stayed, not activated |
| `ACTIVE` | In force |
| `EXPIRED` | The term ran out; the sweep has not cleared the flag yet |
| `INACTIVE` | An instantaneous measure, or swept |

States are derived at display time in that precedence, so a sanction past its expiry reads as expired before the periodic sweep runs.

## Lifting, amending and evidence

### Lift kinds

| Kind | Command | Precedent | Meaning |
|---|---|---|---|
| Vacate | `lift <id>` or `lift <id> vacate` | excluded | Wrongly issued |
| Pardon | `lift <id> pardon` | retained | Rightly issued, remitted |
| Time served | `lift <id> served` | retained | Ended early as served |

The remainder of a lift command is a reason with an optional subset of annotations: `@silent`, `@dry-run`, `@note`, `@notify`, `@probation` (not on a vacate) and the lift-only `@cascade`, which covers the whole joinder chain.

Three gates depend on the loaded sanction and apply on every entry path, the panel and an accepted appeal included:

1. The subject of a sanction does not lift it. No permission overrides this.
2. Lifting a sanction issued by another sender needs `minutiae.lift.foreign`. Ownership follows the sender recorded at issuance, not the name given with `@as`.
3. Lifting a suspension or custody needs `minutiae.lift.blocking`.

A lift rebuilds the online subject's behavioural state from the remaining active sanctions, so one of several overlapping sanctions removes only its own contribution.

```text
/enforce lift 42 pardon @probation(30d) first offence, six months clean
/enforce lift 42 vacate @cascade @dry-run
/enforce liftall rule P.3.2                       preview
/enforce liftall issuer Notch confirm abuse       execute, always as vacate
/enforce unlift 42 clerical error
```

`liftall` matches by primary rule, by attributed staff name or by issuing sender, and requires a preview followed by `confirm`. A criterion that reaches a sanction of the executing player is refused whole. `unlift` reverses a lift and recomputes the active flag from the present time.

### Amendment

`@amend(id)` changes the rule, the reason, the duration or the cited provisions of an existing sanction. The new term keeps the origin of the old one, so the time already spent is credited and recorded. An amendment confirms a provisional hold. Before anything is written, the state being replaced is stored as a revision: rule, reason, expiry, provisions, provisional flag, credited time, measure, behavioural mask, active flag and term start. An amendment that restates the current values stores nothing.

The subject of a sanction does not amend it.

### Evidence records

```text
/enforce evidence <id>                      list, removed records included
/enforce evidence <id> add <link> [type]
/enforce evidence <id> remove <n>
/enforce evidence <id> restore <n>
/enforce evidence <id> purge <n>            console only
```

A link must be `http` or `https`, at most 1024 characters, without whitespace. The optional type is a label of ASCII letters, digits and dashes, at most 24 characters. Each record keeps the rank its author held when adding it.

| Removing | Needs |
|---|---|
| A record the sender added | `minutiae.evidence.remove.own` |
| A record another sender added | `minutiae.evidence.remove.foreign` and a rank strictly senior to the stored rank of its author |
| A record with no stored rank | Its author, or the console |

Removal marks the record with a time and a name and keeps it. A removed record satisfies no evidence demand and is shown greyed in listings and in the panel. `restore` returns it to the file. `purge` is for links that must not be kept: it deletes the record, replaces the exact link text with `[REDACTED]` in the stored annotation string and in the audit entries that recorded the link, and writes an audit entry that names the record by number only.

The subject of a sanction neither adds to nor removes from its evidence.

## Appeals

A player contests a sanction with `/appeal <id> <text>`. The sanction must belong to the player, be unlifted and be appealable. Within the current round there must be no pending appeal, fewer than `appeals.max-per-sanction` appeals, and `appeals.retry-after` must have passed since the latest denial.

```text
/enforce appeals [page]
/enforce appeal <id> accept [reason]
/enforce appeal <id> deny [reason]
/enforce appeal <id> deny final [reason]
/enforce reopen <id> [reason]
```

A reviewer is recused in three cases, for either verdict:

- the reviewer is the appellant or the subject of the sanction;
- the reviewer issued the sanction;
- the reviewer decided an earlier appeal of the same round.

The console is exempt from all three: it is the authority of last resort on a server with one staff member.

An acceptance lifts the sanction as a vacate, so the lift gates are evaluated before the verdict is stored; an appeal is never recorded as accepted while its sanction stays in force. The verdict is a guarded update on the pending status, so one of two concurrent reviewers succeeds.

The denial of the last appeal a round admits, or a denial declared `final`, closes the sanction to further appeal. `reopen` opens it again and starts a new round: the count and the reviewer recusals begin afresh. The subject of a sanction does not reopen it.

## Access guard and behavioural measures

### Access guard

At pre-login the guard looks up the most durable active suspension or custody of the account and waits at most 3 seconds. A failure or a timeout is logged and the login proceeds. The refusal screen carries the reason, the measure and the case number, and for an appealable sanction a line referring the player to staff. A shadowed sanction admits the player and isolates them on join.

### Constraints

| Constraint | Source | Effect |
|---|---|---|
| `MUTED` | `MUTE` | Chat cancelled with a notice; listed command roots blocked |
| `QUARANTINED` | `QUARANTINE`, `@remand` | Moves beyond the radius return to the anchor; a notice at most every 3 seconds |
| `GHOSTED` | `@ghost` | Hidden from others; block, entity and damage interactions cancelled |
| `RUBBERBAND` | `@rubberband` | A move longer than the leash is reverted |
| `SHADOWED` | `@shadow` | Hidden and interaction-voided; chat is delivered to the sender alone |

Each player holds a mask and one expiry per constraint. Overlapping sanctions take the later expiry. Expiry is evaluated on read. The store is rebuilt from the database on join, and the maintenance sweep (every 30 seconds by default) drops expired records and reconciles concealment, so a lapsed ghost becomes visible without rejoining.

### Chat transcripts

Each player has a ring of recent chat lines (50 lines of at most 256 characters by default; 512 players tracked; 15 minutes kept after quit). Lines are serialised to plain text and stripped of control and formatting characters at capture. A snapshot is stored with a sanction that carries `@transcript`, or in mode `ALWAYS` with every connection-blocking or behavioural sanction. The panel shows it as RFC 4180 CSV.

## Staff ranks

`ranks.entries` maps permission nodes to rank identifiers in priority order; the first node a sender holds wins. Display names live in the bundles under `rank.<id>`.

| Rank | Standing |
|---|---|
| Console | Above everything |
| A rank no longer listed, or none recorded | Above every listed rank, below the console |
| Listed ranks | In configured order, the first highest |
| The default rank | Below every listed rank |

A rank is resolved from live permissions and is known only while its holder is connected. The rank cache keeps the last rank each staff account was seen with, in memory and in `staff_rank`. It observes joins and the staff commands `/enforce`, `/me-ban` and `/alam`, and writes only on a change. An account that never held a listed rank is not recorded; one that lost its rank is recorded with the default rank. The cache answers on any thread and for offline accounts, which is what staff immunity and `is_staff` rely on.

## Fingerprinting and evasion detection

### Signals

A session accumulates signals from the connection and from the client settings. At login a probe is formed from the address and the name: full address, subnet, name pattern, the provider label when the address matches a configured CIDR range, and the reverse-DNS pattern when enabled. When a connection-blocking sanction is issued, every signal the session holds is stored with it.

| Signal | Value | Prior mean | Prior count | Half-life | Family, rank |
|---|---|---:|---:|---:|---|
| `ip-full` | Remote address | 0.55 | 12 | 14 d | address, 0 |
| `ip-subnet` | /24 or /64 prefix | 0.40 | 10 | 30 d | address, 1 |
| `ip-rdns` | Reverse-DNS host, digits replaced by `#` | 0.45 | 8 | 30 d | address, 2 |
| `ip-asn` | Provider label from the CIDR catalogue | 0.30 | 8 | 120 d | address, 3 |
| `client-brand` | Client brand string | 0.35 | 8 | 90 d | client, 0 |
| `client-protocol` | Protocol version | 0.35 | 6 | 60 d | client, 1 |
| `name-pattern` | Name with digits replaced by `#` | 0.45 | 8 | none | independent |
| `locale` | Client locale | 0.30 | 8 | 365 d | independent |
| `skin-parts` | Enabled skin-part mask | 0.30 | 6 | 120 d | independent |
| `view-distance` | Render distance | 0.20 | 6 | 60 d | independent |
| `main-hand` | Main hand | 0.10 | 6 | 365 d | independent |

A reverse-DNS lookup runs in a pool of at most 16 threads with a 1.5 second deadline and never on the main thread.

### Reliability

For a signal type $t$, the reliability $m_t$ is the probability that the field agrees when two accounts belong to one person. It is unknown and carried as a Beta belief with the moments

```math
\mathbb{E}[m_t]=\frac{\alpha}{\alpha+\beta},
\qquad
\operatorname{Var}[m_t]=\frac{\alpha\beta}{(\alpha+\beta)^2(\alpha+\beta+1)}.
```

The model consumes a lower confidence estimate, so a type whose reliability is poorly established contributes little:

```math
\hat m_t=\operatorname{clamp}\!\left(\mathbb{E}[m_t]-z\sqrt{\operatorname{Var}[m_t]},\ 10^{-4},\ 1-10^{-4}\right),
\qquad z=0.8.
```

### Coincidence

The probability that two unrelated accounts agree on a value $v$ is estimated from its frequency: $n_v$ distinct accounts bear it out of a corpus of $N$ sanctioned accounts.

```math
u_v=\operatorname{clamp}\!\left(\frac{n_v}{N},\ \frac{1}{\max(N,2)},\ 1-10^{-9}\right).
```

A shared proxy address or a common locale has a large $u_v$ and so carries little or negative evidence. The counts come from an in-memory snapshot of an aggregate table, rebuilt periodically; scoring performs no I/O.

### Evidence

For every probe type on which the candidate holds a stored value, the model sees one observation: an agreement when any stored value equals the probe value, otherwise a disagreement against the most recently stored value. Its weight in bits is

```math
w=\begin{cases}
\log_2\dfrac{\hat m_t}{u_v},&\text{agreement}\\[2ex]
\log_2\dfrac{1-\hat m_t}{1-u_v},&\text{disagreement}
\end{cases}
\qquad
w\leftarrow\operatorname{clamp}(w,\ -12,\ 12).
```

The weight decays with the age $a$ of the stored observation and is attenuated for address-family signals when the probe address is classified as a datacentre or proxy network:

```math
c=2^{-a/H_t}\cdot\kappa\cdot w,
\qquad
\kappa=\begin{cases}0.3,&\text{datacentre address, address family}\\1,&\text{otherwise}\end{cases}
```

Signals derived from one attribute are not independent: a full-address agreement entails a subnet agreement. Within a family the model admits at most two facts, the most specific agreement and the coarsest disagreement that is more specific than it. Every other observation of the family contributes zero and stays in the explanation.

With the prior evasion rate $\pi=0.001$ and a behavioural adjustment $b$, the posterior is

```math
S=\log_2\frac{\pi}{1-\pi}+\sum_k c_k+b,
\qquad
P(\text{same person}\mid\text{evidence})=\frac{1}{1+2^{-S}}.
```

The prior is about $-9.97$ bits: evidence must overcome it, and no login is treated as evasion by default.

### Session correlation

The best candidate is adjusted from temporal activity. Let $h$ be the number of handoffs (one account leaves and the other joins from the same address within 120 seconds), $o$ the number of overlapping session pairs, and $\rho$ the cosine similarity of the two 24-bin hour-of-day histograms.

```math
b=\operatorname{clamp}\!\left(0.75\min(h,8)-1.0\min(o,6)+0.5\max\!\left(0,\ \frac{\rho-0.6}{0.4}\right),\ -6,\ 6\right).
```

Handoffs suggest one operator alternating accounts; simultaneous presence suggests two people. The adjustment is a bounded shift, not a likelihood ratio from a calibrated model.

### Assessment and alerts

The assessment runs on the pre-login thread under `fingerprint.assess-timeout-ms` (1500 ms). An assessment that exceeds it is abandoned and the login proceeds unscored. Every assessment that finds a candidate is published as an `EVASION` event to the dispatch engine, whatever its score. A posterior at or above `flag-threshold` (0.90) raises an alert to holders of `minutiae.fingerprint.alert` and is kept in a memory of 256 alerts.

### Learning and exemptions

```text
/me-ban fingerprint <player>
/me-ban fingerprint adjudicate <suspect> match|distinct
/me-ban fingerprint exempt <first> <second>
/me-ban fingerprint unexempt <first> <second>
```

A verdict updates the belief of every signal type whose agreement carried the alert: `match` adds one to $\alpha$, `distinct` adds one to $\beta$ and records the pair as distinct persons. An exempt pair is never proposed as a candidate in either direction. Beliefs and exemptions persist.

### Clustering

The panel resolves account clusters in two phases over the shared-signal graph. Let $b$ be the number of accounts bearing a value.

| Class | Condition | Treatment |
|---|---|---|
| Hard link | $b\le 3$ and the type is hard-eligible (`ip-full`, `name-pattern`) | Accounts are united unconditionally |
| Soft link | $b\le 12$ otherwise | Weight $\log_2(N/b)$ bits accumulates between groups; groups merge at 8 bits |
| Discarded | $b>12$ | No edge |

Discarding ubiquitous values keeps a public proxy from fusing the server into one cluster. The index is rebuilt at most every 30 seconds from up to 50,000 edges.

### Proxy caveat

Behind a proxy without address forwarding every connection presents the proxy address and the address family degrades silently. A sentinel watches the first eight distinct accounts of a session and logs an error when they all share one address. It reports the condition; it cannot repair the configuration.

## ALAM

ALAM is a declarative, statically typed language for enforcement automata. Units are `*.alam` files at the top level of the `alam/` directory of the data folder; files in subdirectories are libraries reached through `import`. The full language reference is at <https://minutiae-enf.github.io>. This section covers the basic constructs and what happens to a unit between the file and a firing. A reference unit ships in the jar as `alam/example.alam`.

### Basic constructs

```text
unit        := { decl }
decl        := "import" TEXT ";"
             | "const" type IDENT "=" expr ";"
             | "schema" IDENT "{" { type IDENT ";" } "}"
             | "matrix" "<" type ">" IDENT "{" { "row" "(" exprs ")" ";" } "}"
             | "transform" "<" type "->" type ">" IDENT "=" expr ";"
             | "expand" expr ";"
             | "template" "<" tparams ">" [ "where" "{" { expr ";" } "}" ] kind IDENT "=" expr ";"
             | "template" "<" ">" kind IDENT "<" sargs ">" "=" expr ";"
             | "rule" "<" events ">" IDENT [ "exclusive" ] "{" condition "=>" "verdict" "=" expr ";" "}"
             | "automaton" IDENT [ ":" IDENT ] "{" { item } "}"
condition   := "condition" "{" "trigger" "=" expr ";" "guard" "=" expr ";" "}"
item        := "priority" [ "-" ] INT ";" | "use" IDENT ";" | "override" "<" IDENT ">" "use" IDENT ";"
kind        := "verdict" | "guard"
```

```text
const Int FLOOD_LENGTH = 120;

template<Measure M, Duration D>
where { D <= 30d; }
verdict ladder = (e) -> Sanction {
    .target      = e.subject,
    .layout      = "",
    .cite        = { P.2.1 },
    .measure     = M,
    .duration    = Duration::Fixed(D),
    .escalation  = Escalation::None,
    .annotations = { Annotation::Reason(concat("chat flood, sanctioned for ", text(D))) },
    .attribution = Attribution::System,
    .dry_run     = DryRun::InheritSafety,
};

rule<Chat> mute_flood exclusive {
    condition {
        trigger = Trigger::Repeated { .count = 5, .within = 30s, .group_by = GroupBy::Subject };
        guard   = (e) -> e.length > FLOOD_LENGTH && prior >= 1
            where { prior = precedent(e.subject, P.2.1) };
    }
    => verdict = (e) -> select {
        e.length > 2 * FLOOD_LENGTH => ladder<Measure::MUTE, 6h>(e),
        otherwise                   => ladder<Measure::MUTE, 1h>(e),
    };
}

automaton chat_watch {
    priority 10;
    use mute_flood;
}
```

- **Control flow:** `select { cond => e, otherwise => e }`, `match (x) { pattern where cond => e, _ => e }`, and bindings `expr where { x = ..., y = ... }`. There is no `if`.
- **Types:** `Bool`, `Int`, `Real`, `Text`, `Duration`, `Rule`, `Account`, lists `T[]`, records, sums, functions. No implicit conversion exists: `Int` and `Real` meet only through `to_real`, `round`, `floor` and `ceil`, and text is joined with `concat`.
- **Effects:** two levels, `PURE` below `QUERY`. Guards may read the environment; verdicts, constants, triggers and template constraints are pure.
- **Records are total:** every field of `Sanction` and `Layout` is mandatory. Absence is an explicit constructor such as `Escalation::None`.
- **Templates:** parameters over measures, annotations, durations, integers, text, rules and lists of these; specialisations by value, by wildcard or by an inclusive range.
- **Automata:** a named set of rules, optionally derived from a parent with per-event `override`.

### Events

| Event | Fields besides `subject` and `subject_name` |
|---|---|
| `Chat` | `message: Text`, `length: Int` |
| `Break`, `Place` | `block: Text` |
| `Login` | `ip: Text` |
| `Evasion` | `score: Real`, `banned: Text` |
| `Command` | `command: Text` (lower-cased root), `args: Text` |
| `Death` | `killer: Text`, `cause: Text` |
| `Kill` | `victim: Text` |
| `Quit` | none |
| `Sign` | `text: Text` |
| `Anvil` | `name: Text` |
| `Book` | `title: Text`, `pages: Int` |

### Triggers

| Trigger | Fires |
|---|---|
| `Trigger::Atomic` | On every event that passes the guard |
| `Trigger::Cooled { .every }` | At most once per subject per span |
| `Trigger::Repeated { .count, .within, .group_by }` | When the event has recurred `count` times within the span, per partition; the window then resets |
| `Trigger::Sequence { .within, .group_by, .steps }` | When the steps are observed in order within the span; guard and verdict receive every participating event |

Partitions are `GroupBy::Subject`, `GroupBy::Global` or `GroupBy::Field(name)`.

### Built-ins

| Kind | Names |
|---|---|
| Environment reads (guards only) | `precedent(Account, Rule)`, `fingerprint_score(Account)`, `is_online(Account)`, `is_staff(Account)`, `now()` |
| Text | `concat`, `lower`, `upper`, `trim`, `contains`, `starts_with`, `ends_with`, `replace`, `substring`, `length`, `text` |
| Numbers | `to_real`, `round`, `floor`, `ceil`, `min`, `max`, `abs` |
| Lists | `length`, `contains`, `any`, `all`, `filter`, `map` |
| Operators | arithmetic with `%`, comparison, `&&`, `||`, `!`, and `~` for a regular-expression search |

### Compilation

A unit passes through eight phases. All share one diagnostic list; each diagnostic has a stable code, a position and, where the position addresses the planned text, the source line with a caret.

| Phase | Work | Codes |
|---|---|---|
| Lexing | One left-to-right pass into a structure-of-arrays token buffer; keywords are matched in place without allocation | `L` |
| Parsing | Recursive descent with bounded speculation for instantiation arguments and lambdas; a broken declaration is dropped and its siblings kept | `P` |
| Import resolution | Imported declarations are spliced at the import; each path once per unit; cycles and paths that leave the directory are rejected; automata of a library are not armed | `I`, `W005` |
| Elaboration | Declaration-before-use name binding, bidirectional type checking, effect checking, exhaustiveness and reachability of `match`; literal patterns of `~` are compiled here | `E` |
| Evaluation | Constants, matrices, transforms, template instantiation with memoisation, expansion, automaton set algebra; guards and verdicts are captured as closures, never run | `V`, `W001` |
| Verification | Rule citations, layout and trigger invariants, pattern hazards, and every sanction descriptor a verdict can produce | `R`, `W` |
| Lowering | Triggers become counts, millisecond spans and partition selectors; layouts become registry definitions | none |
| Layout binding | Descriptors issued under a layout are checked against the layouts as the registry will hold them | `R`, `W007` |

Evaluation runs only when the earlier phases produced no error, and a plan is published only when evaluation and verification did. A unit yields a complete plan or none.

### Verification of sanction descriptors

The verifier walks the syntax reachable from each verdict: closure bodies, every branch of `select` and `match`, `where` bindings, function constants and the body a template instantiation selects. A field is statically known when it reduces without the event; a field written as `select` or `match` contributes one alternative per branch.

| Code | Checks |
|---|---|
| `R001` | Every cited rule identifier exists in the registry |
| `R002`-`R005` | Stamped layouts: temporal invariant, ladder shape, non-blank key, configuration-scoped annotations |
| `R006` | Measure and duration agree with the temporal class |
| `R007` | Each annotation has a catalogue entry and valid parameters |
| `R008` | The annotation set has no conflict and no unmet requirement |
| `R009` | The system actor holds the permission of every annotation and directive, of the layout's annotations, and of a commutation |
| `R010` | A literal `~` pattern has no shape with exponential backtracking, such as `(a+)+` |
| `R011` | The trigger window does not exceed the limitation period of the primary rule |
| `R012` | A named layout exists and is enabled |
| `R013` | A fixed duration outside the layout guideline carries `Annotation::Depart` |
| `W003` | A rule is a member of no automaton |
| `W006` | `Escalation::Steps` without a layout engages no ladder |
| `W007` | A check could not be established statically |

When one field varies by branch, every invalid combination is an error. When several vary, an invalid combination may be excluded by a shared condition, so it is an error only when all combinations are invalid, and a warning otherwise.

Layouts depend on the units, since a unit may stamp them. Loading is therefore two-phase: every unit is planned without layouts; the layouts are compiled from the file and from the stamped definitions; the layout uses of each unit are checked; a failing unit is removed together with its stamped layouts and the check repeats until no unit fails.

At boot a rejected unit is skipped. On reload one rejected unit fails the whole reload and the previous plans stay in force.

### Dispatch

For each incoming event the engine tries the rules bound to its kind in descending automaton priority.

1. An automaton whose breaker is open is skipped.
2. The guard is applied. A guard fault counts as an unsatisfied guard.
3. The trigger state advances: the recurrence window, the cooldown, or the sequence match.
4. The verdict is applied and yields a sanction descriptor. A fault takes a throttle unit and is recorded.
5. On an `Evasion` event the score is held to the standard of proof of the requested measure. A shortfall is recorded and takes no throttle unit.
6. An armed automaton spares an immune target: the firing is held to dry-run and reported.
7. The throttle admits or refuses the firing.

A rule declared `exclusive` whose trigger and guard held claims the event: rules ordered after it are not gated at all, whatever the outcome of its verdict.

**Standards of proof.** `standards` maps measures to the posterior an automaton must hold on an evasion event. The shipped values are `WARN` 0.5, `MUTE` 0.6, `SUSPENSION` 0.8 and `CUSTODY` 0.95; an unlisted measure takes the standard of the nearest lighter listed one.

**Throttle and breaker.** Each automaton may fire `alam.throttle.per-minute` times in a sliding minute. A breach opens its breaker for `cooldown-seconds`; zero holds it open until `/alam rearm`.

**Arming.** An automaton that is not armed evaluates in forced dry-run. Arming comes from `alam.armed`, `alam.armed-automata`, or a runtime decision recorded with `/alam arm` and `/alam disarm`. A runtime decision takes precedence in both directions and is persisted.

**Staff immunity.** With `alam.immune-from` empty, a target whose last known rank is any listed rank is spared; with a rank identifier, that rank and senior ones; with `none`, nobody. A spared firing takes no throttle unit, so staff cannot open the breaker of an automaton that watches them. Reports are bounded instead: one per rule and target per minute. A definition that watches `/deop` therefore cannot sanction the people who wrote it, and a compromised staff account is still reported.

**Guard environment.** Precedent and fingerprint scores are served from a cache with a 30-second lifetime. A miss returns a neutral value and schedules a fill off the event thread, so a guard performs no I/O.

**Firing.** The descriptor is translated into the command surface and driven through the same resolver and executor as a manual command, under the permission set of the system actor.

| Descriptor field | Becomes |
|---|---|
| `layout` | The `::key` selector |
| `cite` | `@count` per rule; without a layout the first is the primary rule |
| `measure` | `@measure` without a layout, `@commute` with one |
| `duration` | `duration=` for `Duration::Fixed`; nothing for `Duration::Permanent` |
| `escalation` | `@escalate` for `Escalation::Steps` |
| `annotations` | Their tokens; `Annotation::Reason` becomes `reason=` |
| `attribution` | `@as(name)`; the system actor's name when it holds the `as` grant |
| `dry_run` | `@dry-run` when forced, when the automaton is not armed, or for an immune target |

Every firing that is not a simulation is recorded in `alam_firings` as issued, dry run or rejected.

### Inspection

```text
/alam list
/alam simulate <kind> <subject> [data]
/alam validate <file>
/alam arm <automaton>
/alam disarm <automaton>
/alam rearm [automaton]
```

`simulate` gates every candidate in dry-run without touching window, sequence, throttle or breaker state, and prints one line per rule with its decision.

| Decision | Meaning |
|---|---|
| `PASS` | The rule fires |
| `GUARD_FAIL`, `GUARD_ERROR` | The guard was not satisfied, or faulted |
| `WINDOW_WAIT`, `COOLING` | The recurrence window or the cooldown has not admitted the event |
| `TRIPPED`, `THROTTLED` | The breaker is open, or this firing opened it |
| `BELOW_STANDARD` | The score is below the standard of the measure |
| `VERDICT_ERROR` | The verdict faulted |
| `SUPPRESSED` | An exclusive rule ahead claimed the event |
| `IMMUNE` | The target is immune and a report was sent within the last minute |

`validate` plans one file against the layouts as they would stand with it and prints its diagnostics with the source line.

## Multi-server deployment

Several servers behind a proxy share one MySQL database. With `network.enabled: true` each instance has a stable identifier, configured or generated into the `server-id` file.

Effects reach the subject on another instance as directives: rows in the shared database, written by the origin and read by every other instance by polling above a persistent cursor.

| Directive | Applied as |
|---|---|
| `KICK` | Removes the subject when online there, with a localised screen |
| `SYNC_BEHAVIOUR` | Rebuilds the subject's behavioural state from the database |

Delivery is at least once and ordered per instance; both handlers are idempotent. A directive expires after its lifetime (120 seconds by default). An instance that was offline longer misses it by design: the join-time path derives the same state from the authoritative tables, and the access guard reads the shared database directly.

Recurrence windows, sequence matches, throttles and breakers are local to an instance. Runtime arming decisions are shared through the database and adopted on reload.

The proxy must forward addresses and profiles: Velocity modern forwarding, or BungeeCord `ip_forward` with the matching Paper settings.

## Web panel

The panel is a registry-style navigator served by the JDK HTTP server. Bind it to loopback, or place it behind a reverse proxy that terminates TLS.

### Hives

| Hive | Content |
|---|---|
| `HKEY_CASES` | Player, then measure, then enforcer, then sanction. Each sanction holds provisions, signals, transcript, rationale, amendments, joined cases, audit trail, evidence and revisions |
| `HKEY_APPEALS` | Appeals by appellant and in aggregate |
| `HKEY_AMENDS` | Amendment entries and per-sanction histories |
| `HKEY_FINGERPRINTS` | Signal values by type, account clusters, online suspects with the per-signal evidence |
| `HKEY_SYSTEM` | Schema version, uptime, counters, automata with their rules and firings, the global audit trail |

Path segments and value names are technical and never translated. Captions arrive from the server in the default locale; the client fetches its own interface strings from `/api/strings`.

### Access

A login exchanges a configured token for a session: a random 256-bit identifier held in memory for 12 hours and carried in an `HttpOnly; SameSite=Strict` cookie, with `Secure` on a non-loopback bind. The token never leaves the login request. Token comparison is constant-time over the whole token set. Five failed logins from one address within 5 minutes refuse that address for 15 minutes.

Every request other than `GET` must come from the panel's own origin or an allowed one, and must declare a JSON body. Bodies are limited to 64 KiB and must be one flat JSON object. A storage stage that does not answer within 10 seconds yields `504`.

### Actions

A token has the role `read` or `write`. A write session may lift a sanction, accept or deny an appeal, and issue a sanction from a specification. Each action runs through the same paths as a command, under a synthetic sender that carries the operator name of the token and a fixed permission set. The set omits `@as`, aggravating commutation and amendment. A sender without an account is matched to the subject of a sanction by name, so a token named after a sanctioned player cannot lift that player's sanction.

Errors carry a machine identifier, such as `origin-rejected` or the bundle path of a resolve failure, never display text.

## Localisation

Every string shown to a player or to staff is rendered from `lang/<tag>.yml`. English and Russian ship in the jar. Templates use `&` colour codes with `&#rrggbb` hex and `{name}` placeholders. A scalar placeholder value is stripped of colour codes, so a name or a reason cannot inject formatting.

A template is resolved per key through a chain: the recipient's locale tag, its language part, the default locale, the embedded bundle of the default locale, embedded English. The embedded layer fills keys that an on-disk bundle predates; the load reports how many keys each bundle lacks.

- **Rich placeholders:** `{measure}`, `{duration}`, `{kind}` and `{rank}` are rendered at delivery in each recipient's locale. `{reason}` is abbreviated inline with a hover card.
- **Rank forms:** a locale with grammatical case defines `rank.<id>.by` for the agentive context; English defines the base entry only.
- **Durations:** units are bundle templates with a count placeholder; weeks are used only for a whole number of weeks.

The refusal screen and the panel use the default locale. Log output, ALAM diagnostics and audit detail are English.

## Storage

All access goes through one facade over six areas: sanctions, appeals, fingerprint, directives, audit and directory. Queries are written once against the common subset of SQL; a dialect renders data definition, conflict resolution, case-insensitive comparison and bounded deletion.

| Backend | Notes |
|---|---|
| SQLite | WAL journal, `synchronous=NORMAL`, foreign keys on, busy timeout per connection |
| MySQL, MariaDB | InnoDB, `utf8mb4`; required for multi-server use |

The pool opens all its connections at boot (four by default), reuses the most recently released one first, validates on borrow and replaces a dead connection. A borrow that waits longer than the acquisition timeout fails. A transaction commits on return and rolls back on any failure.

### Schema

Migrations are forward-only and append-only. Column addition and index creation are preceded by catalogue introspection, so a revision that failed partway on a backend without transactional data definition is safely applied again on the next boot.

| Table | Holds |
|---|---|
| `bans`, `provisions` | Sanctions with their procedural state, and additional cited rules |
| `appeals` | Appeal lifecycle |
| `audit`, `case_notes` | Action log and internal notes |
| `sanction_trace`, `sanction_revision` | Decision inputs per sanction; the state before each amendment |
| `evidence` | Evidence links with removal marks |
| `chat_transcript` | Chat lines stored with a sanction |
| `signals`, `signal_freq`, `corpus_stat`, `signal_belief`, `fingerprint_exempt` | Fingerprint signals, frequency aggregate, learned reliabilities, distinct-person pairs |
| `session_interval`, `activity_hist`, `ip_history` | Session spans, hour-of-day histogram, address observations |
| `alam_firings`, `alam_arming` | Firing log and runtime arming decisions |
| `directives`, `directive_cursor` | Cross-server directives and per-instance cursors |
| `usernames`, `staff_rank`, `preferences`, `rules_cache` | Name history, last known ranks, report preferences, rule mirror |

Timestamps are epoch milliseconds; zero means the event does not exist. `Behaviour`, `SignalType` and `LiftKind` are stored by ordinal and may only be appended to.

### Retention

Disabled by default. When enabled, a prune removes derived rows older than their horizon; sanctions, appeals and rules are never pruned.

| Data | Default horizon |
|---|---:|
| Fingerprint signals | 365 days |
| Chat transcripts | 90 days |
| Closed session intervals | 180 days |
| Audit entries | 730 days |
| Automaton firings | 90 days |
| Address history | 365 days |

`/me-ban prune` shows the horizons; `/me-ban prune confirm` runs the prune.

## Notifications

A channel is one of four types: `STAFF` (online holders of a permission, each in their own locale), `CONSOLE`, `LOG`, or `WEBHOOK` (a JSON body with one `content` field posted to a URL). `@notify(channel, ...)` routes a sanction summary. Appeals, appeal decisions, reviews, signature requests, bulk lifts, reinstatements and automaton firings go to `notify.default-channels`.

## Permissions

Leaf nodes default to false and are granted through two bundles.

- **`minutiae.staff`:** issuance, lifting as vacate, pardon or time served, foreign lifts, info, docket, evidence, second signature, appeal review, mitigating commutation and the common annotations.
- **`minutiae.admin`** (operators): everything in the staff bundle, plus aggravating commutation, waivers, `@shadow`, `@remand`, `@backdate`, `@as`, amendment, blocking lifts, chain and bulk lifts, reinstatement, final denial, reopening, evidence restoration, adjudication, reload, prune and the `/alam` commands.

| Node | Grants |
|---|---|
| `minutiae.annotation.<name>` | Use of the annotation |
| `minutiae.commute.mitigate`, `.aggravate` | Commutation toward a lighter or a harsher measure |
| `minutiae.lift.pardon`, `.served` | The lift kinds that keep precedent |
| `minutiae.lift.foreign`, `.blocking` | Lifting another sender's sanction; lifting a suspension or custody |
| `minutiae.lift.cascade`, `.bulk`, `.reinstate` | Chain lift, bulk lift, reinstatement |
| `minutiae.evidence.remove.own`, `.foreign`, `minutiae.evidence.restore` | Evidence removal and restoration |
| `minutiae.command.cosign` | Second signature |
| `minutiae.appeal.submit`, `.review`, `.final`, `.reopen` | Appeal submission (default true), review, final denial, reopening |
| `minutiae.fingerprint.alert`, `.adjudicate` | Evasion alerts; verdicts and exemptions |
| `minutiae.command.alam`, `.rearm`, `.validate`, `.arm` | Automaton inspection and control |
| `minutiae.rank.<id>` | Rank attribution |

No permission lets the subject of a sanction lift it, amend it, reopen it to appeal, alter its evidence or decide an appeal against it. The console is exempt.

## Commands

```text
/enforce <spec>                                       issue a sanction
/enforce help
/enforce info <id>
/enforce docket <player> [all] [page]
/enforce lift <id> [vacate|pardon|served] [@modifiers] [reason]
/enforce unlift <id> [reason]
/enforce liftall rule|staff|issuer <value> [confirm [reason]]
/enforce cosign <id>
/enforce evidence <id> [list | add <link> [type] | remove <n> | restore <n> | purge <n>]
/enforce appeals [page]
/enforce appeal <id> accept|deny [final] [reason]
/enforce reopen <id> [reason]

/appeal <id> <text>

/me-ban ping
/me-ban rules [id]
/me-ban layouts [key]
/me-ban annotations [name]
/me-ban verbose [on|off]
/me-ban reload
/me-ban prune [confirm]
/me-ban fingerprint <player>
/me-ban fingerprint adjudicate <suspect> match|distinct
/me-ban fingerprint exempt|unexempt <first> <second>

/alam list
/alam simulate <kind> <subject> [data]
/alam validate <file>
/alam arm|disarm <automaton>
/alam rearm [automaton]
```

## Configuration

| Section | Governs |
|---|---|
| `messages` | Default locale, per-player locale, inline reason length |
| `ranks` | Rank catalogue in priority order |
| `broadcast` | Public announcements of sanctions and lifts |
| `storage` | Backend, pool, retention |
| `maintenance` | Sweep interval, session grace, frequency refresh |
| `escalation` | Probation mode `STEP` or `MULTIPLIER` and its factor |
| `provisional` | Cap of a provisional hold |
| `appeals` | Appeals per round and retry interval |
| `double-jeopardy` | Window of the repeat refusal |
| `cosign` | Measures, term threshold and window of the second signature |
| `standards` | Standards of proof and the evidence threshold |
| `rules`, `layouts` | Registry file names |
| `annotations` | `implies`, `requires`, `conflicts` |
| `fingerprint` | Capture weights, assessment timeout, reverse DNS, evidence model, CIDR catalogue, correlation, clustering |
| `behaviour` | Quarantine anchor and radius, blocked commands, leash |
| `notify` | Channels and defaults |
| `alam` | Arming, immunity, throttle, system actor |
| `network` | Directive bus, server identifier, poll interval, directive lifetime |
| `web` | Bind, port, tokens, allowed origins, login lockout |
| `chat-history` | Capture mode and bounds |

## Limits

| Quantity | Bound |
|---|---:|
| Annotations in the catalogue | 64 |
| Evidence link / type label | 1024 / 24 characters |
| Recurrence count of a trigger | 1 to 10,000 |
| Automaton priority magnitude | 1,000,000 |
| Evaluation depth at compile time / at dispatch | 512 / 256 |
| Diagnostics printed per `/alam validate` | 24 |
| Recent identifiers kept for completion | 64 per kind |
| Retained evasion alerts | 256 |
| Web sessions / session lifetime | 256 / 12 hours |
| Web request body | 64 KiB |
| Panel rows per listing / sanctions per subject | 250 / 500 |
| Directives per poll | 64 |
| Sanctions claimed per review or signature poll | 16 |
| Pre-login waits: access guard / evasion assessment | 3000 ms / 1500 ms |

## Failure posture

The answer to a fault is the least destructive one.

- **Storage fault at pre-login:** logged, and the login is permitted.
- **Slow evasion assessment:** abandoned for that login.
- **Malformed layout, channel, CIDR entry or rank entry:** reported and skipped. Malformed rules abort the boot.
- **ALAM:** an unarmed automaton runs in dry-run, a saturated one opens its breaker, a guard fault is an unsatisfied guard, and a unit that fails any phase arms nothing.
- **Reload:** a component that fails keeps its previous state.
- **Network:** a replayed directive is idempotent and a missed one is derived again on join.
- **Unknown stored values:** a measure name or a lift kind that the running version does not know is shown as stored or read as the fail-safe value.

Two files matter operationally. `server-id` must survive restarts on a networked instance, since the directive cursor is keyed by it. A SQLite database in WAL mode is three files (`minutiae.db`, `-wal`, `-shm`); back up all three.

## Building

```text
gradlew build        shaded jar in build/libs/
gradlew test         unit tests; no server is started
gradlew runServer    Paper 1.21.4 development server with the plugin
```

The tests cover the lexer, parser, elaborator, evaluator, verifier, layout binding, the dispatch gates and immunity, the term calculator, the appeal decision path, the SQL stores on a file-backed SQLite database, the rank cache, message bundles and the JSON parser. `BundleCoverageTest` fails the build when a message key lacks a template in either shipped bundle. Behaviour that needs a live server, such as listeners, kicks and the panel transport, is checked on a server.