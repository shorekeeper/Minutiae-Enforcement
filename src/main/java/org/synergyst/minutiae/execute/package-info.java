/**
 * Issuance, lifting, review, and appeal of sanctions.
 *
 * <h2>Invariants</h2>
 * <p>The following properties are deliberate. Each mirrors a procedural guarantee, and a change that weakens one is a change of policy, not a refactoring.
 * <ul>
 *   <li><b>Presumption against evasion.</b> The fingerprint model starts every login from the prior {@code fingerprint.evidence.prior-evasion-rate}, a small probability. Evidence must overcome the prior; no login is treated as evasion by default.</li>
 *   <li><b>Precedent is rule-scoped.</b> Escalation and the warn-first gate count prior sanctions under the same rule, or within the same joinder chain, and nothing else. Conduct under an unrelated rule never aggravates a sanction: a history of chat offences does not lengthen a sanction for griefing.</li>
 *   <li><b>A provisional hold is not a finding.</b> A sanction issued as a holding action does not count toward precedent until an amendment confirms it, and its duration is cut to the configured cap at issuance, so a hold never becomes an open-ended sanction by neglect.</li>
 *   <li><b>Lenity is asymmetric.</b> Commuting a layout's measure toward a lighter one is a staff capability; commuting toward a harsher one is an administrative capability. Doubt is resolved in favour of the subject, so the cheaper grant is the mitigating one.</li>
 *   <li><b>A vacated sanction leaves precedent; a pardoned or served one stays.</b> Vacating declares the sanction wrongly issued, so it cannot aggravate a later one. An accepted appeal always vacates.</li>
 *   <li><b>Nobody rules on their own decision.</b> The sender that issued a sanction may not decide an appeal against it, and neither may a party of the appeal: its appellant, the subject of the sanction, or a staff member who opened or entered the case. The issuer is recorded separately from the attributed staff name, so attribution under another name does not avoid the recusal.</li>
 *   <li><b>Nobody disposes of a sanction imposed on themselves.</b> The subject of a sanction may neither lift it, directly, through a chain, or through a bulk criterion, nor amend it, nor reopen it to appeal, nor add to or remove from its evidence, whatever grants the subject holds. The console is exempt.</li>
 *   <li><b>A contested record stands still.</b> While an appeal against a sanction is pending, the sanction is not amended, its evidence is not removed, and it is not lifted under a kind that keeps it in precedent. Vacating, adding evidence, and the console are not held back, and a provisional hold may still be confirmed.</li>
 *   <li><b>The file of a case is kept.</b> Removing evidence marks the record and keeps it, and an amendment records the state it replaces. Only the console erases an evidence record, and what it erases is the link, never the fact that a record existed.</li>
 *   <li><b>The subject is told the charge.</b> A refusal screen and a behavioural notice carry the reason, the measure, and the case number, and a sanction that may be contested says how. A covert sanction is the single exception, since announcing it would defeat it.</li>
 * </ul>
 */
package org.synergyst.minutiae.execute;