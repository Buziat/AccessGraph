# Authorization decisions and acceptance examples

## Engine boundary

The application assembles a consistent snapshot for the selected simulation containing employee and resource attributes, the requested action, context, policies and evaluation mode. Supply time as an input if a policy needs it. Preserve the distinction between a missing attribute and a known false value.

The plain Java engine accepts the snapshot and returns a decision and an evaluation trace. It has no database, HTTP or web framework dependencies. The caller retrieves data and records results. For identical inputs and policy order, the decision and trace should be reproducible.

Test the boundary separately. After Sally transfers departments, the next request must use her new department while retaining any unchanged project memberships. Replaying her earlier snapshot should still reproduce the earlier decision and explanation.

## 1. Evaluate attributes

Each request identifies an employee, an action, a resource and relevant context. Use attribute-based access control (ABAC). Departments, roles and project assignments can supply attributes. A relationship in the graph grants access only when a policy says it does.

## 2. Apply mandatory requirements before grants

Evaluate every relevant mandatory requirement. Report all failed requirements and distinguish them from missing information. An inapplicable rule has no effect. If missing information prevents deciding whether a mandatory restriction applies, treat it as indeterminate. An [explanation](../app/src/main/java/accessgraph/company/Explanation.java) names only the missing facts that left the result open.

Grant access only when all mandatory checks pass or are inapplicable and at least one grant succeeds. An indeterminate grant cannot establish permission on its own. An independent valid grant can still succeed. If no grant succeeds, deny the request.

## 3. Keep the decision identical across modes

| Behavior | Standard | Explain |
| --- | --- | --- |
| Mandatory checks | Evaluate all | Evaluate all |
| Grant checks after a failed or indeterminate requirement | Skip | Evaluate all for diagnosis only |
| Grant checks when requirements pass | Stop at the first permit | Evaluate all |
| Decision | Apply the two-stage rule | Apply the same rule |

A skipped check is different from a failed check. When a mandatory requirement blocks access, Explain mode must distinguish matching grants from effective permission.

## 4. Derive the interface from company data

The persona selector reads the current company’s employee records. Use the same policy engine to determine available screens, visible resources and allowed actions. Recheck the requested action in the application logic before carrying it out. Changing an employee’s attributes or a policy must take effect without editing interface code.

Keep the persona switcher separate from simulated permissions so a visitor can always switch back. Anyone using the demo can select an administrator. Use fictional records only. Persona selection does not establish identity.

## 5. Administer the company through the same engine

Editing policies, assigning roles, editing the organization and inspecting other people's access are actions. Policies can grant them like any other action. Company settings count as internal, so a requirement such as training also applies to someone who holds a limited right.

**Protected administrator rule (Step 14).** An employee with the administrator role for the whole company can always perform these actions, and since Step 32 any other. No policy or requirement can block that, so no change can lock everyone out. No policy is asked about them, so the explanation says only “Is admin” under both the required rules and the ways to get access, and the map shows only that role leading to documents.

- **At least one administrator.** Removing the last one is refused. The check and the removal happen under one lock, so two administrators cannot both leave at the same moment.
- **No route to administrator.** A policy can let someone assign roles or manage people. Only an administrator can add or remove an administrator.
- **Documents are included since Step 32.** An administrator can see, read and approve every document. No required rule or limit applies, including training and restricted documents.

| Should an administrator open every document? | Cost |
| --- | --- |
| Yes, the administrator can do everything (chosen) | One stolen or misused account exposes the whole company. Reading leaves no trace, because the history records only changes. |
| No, only administer (Steps 14 to 31) | An administrator could change a policy to get in. That took an extra step and appeared in the history. |


The accepted cost is an exception written in Java that policies cannot switch off. Whoever holds the role is trusted completely. The main alternative was to try each change on a copy and refuse it if nobody could edit policies afterwards. It needs no exception, but every change that affects access must run the check.

Every change checks permission after locking the simulation and keeps the lock until it is saved. The permission cannot be removed in between.

View As is not a login. Whoever has a simulation's random id controls that simulation. This is acceptable only because all of the data is fictional.

## 6. Decide what stays hidden

**Step 15 decision.** A document someone cannot open is either locked or hidden. Locked shows its name and the reason. Hidden gives no sign that it exists. Seeing a document is an action called `discover`, decided by the same engine and by policies that an administrator can edit.

| Document | Default |
| --- | --- |
| Belongs to one of the person's departments, or to a project that such a department runs | Visible |
| Belongs to one of the person's projects | Visible |
| Belongs to a department below one the person manages, or to a project run there | Visible |
| Anything else | Hidden, unless the person can use it |

To make an exception for one document, add a requirement that hides it or a grant that reveals it. Both can name `resource.id`.

- **Use implies sight.** Anyone who can read or approve a document can see it, even if no policy mentions discovering it.
- **Default requirements limit use, not sight.** Someone whose training record is missing sees locked documents and the reason.
- **Hidden documents are not mentioned.** The document list leaves them out without a count. A question about one gets the same answer as a question about a document that does not exist. Someone who may inspect access gets the real answer.
- **Membership still reaches up.** Someone in Backend sees Engineering's documents. They do not see those of Hardware, a sibling.

The accepted cost is that a name can reveal a secret. A sensitive document is visible to its whole department until someone adds an exception, and forgetting to do so causes no error. In the other direction, a person cannot ask for access to a document they do not know exists, so someone else has to offer it.

## 7. Preview every change

**Step 16 decision.** An administrator sees who would gain or lose access and confirms before anything is saved. Changes are rare and mistakes are costly, so the extra click is worth it. The accepted cost is that click, and the risk that people confirm out of habit without reading.

The server enforces this. The only way to change a company is to send back the token from a preview. Resetting a simulation is a control for the visitor and has no preview.

- **Real decisions.** A preview applies the change to a copy and asks the engine about every person, document and action, before and after.
- **An edit shows what it writes over.** The preview lists the old and the new value of everything the edit itself changes, such as “Took Hana out of Hermes”. Someone whose form has been open for a while sees what it would undo.
- **What was shown is what happens.** The token is a fingerprint of the change, those edits and the effects. Confirming works them out again under the lock. It tells apart two things with the same name. If someone else's change has altered them, nothing is saved and the page shows what is different now. An unrelated change does not get in the way.
- **Confirming twice adds one thing.** If the answer to a confirmation gets lost, the page can send it again. The preview of an addition contains a random number, and the server makes the id of the new thing from the company, the person, the change, that number and the token. If the id is already taken, this same confirmation took it, and the second one does nothing. It still needs the person to have the right at that moment. Adding a second thing on purpose starts with a new preview. One case is not covered: a repeat that arrives after the new thing was removed again adds it once more.
- **Limited rights.** A preview for someone who may not inspect access is partial. Section 8 describes it.

Two limits apply. A preview covers access today, not what a change makes possible later. Making Henry lead of Hermes changes nothing while his training record is missing, and lets him approve once it is complete. The work also grows with the number of people times documents, so a large company would need a faster method.

## 8. Show limited administrators a partial preview

**Step 17 decision.** Someone may be allowed to make a change without being allowed to inspect everyone's access. Their preview shows only the effects on documents they can already see themselves. It never shows effects on administrative rights. In the sample company, Maya in Human Resources manages people and some roles this way.

- **The preview always says that it is partial.** Saying so only when something was left out would reveal that something was.
- **Only what they see now counts.** A change can let the person see more, such as a policy about themselves. Its preview does not show names that they would learn from it.
- **The token covers only what was shown.** A token for all effects would let someone test guesses about a hidden document against it. It would also change when a hidden effect changed. For a policy, the token covers the exact logic too, because two that differ could read the same. Which hidden document it names is left out.
- **Edits are shown, and what follows from them is not.** They see the values that they write over. They are not told that a request or an exception for a document ends, because that could be a hidden one.
- **The screens load only what is needed.** Hidden documents and policies are not sent to the browser. A hidden document cannot be edited, and trying gives the same answer as for one that does not exist.
- **Nobody chooses the id of a new thing.** A chosen id could collide with a hidden document and reveal it. Policies sent as logic are the exception, and those cannot use an id that looks like the server's own.
- **Recording takes the right for every fact that is named,** even if its value would stay the same. Otherwise someone could try values until one is accepted, and so learn what is recorded.

The accepted cost is that a limited administrator can give access without knowing it. Someone with full rights has to notice, which is one purpose of the planned audit log. One small leak remains. Removing a person who owns a document is refused, which tells a limited administrator that the person owns something.

## 9. Limit which roles someone can give out

**Replaced in Step 20.** The right now belongs to a person instead of a role. Section 11 describes it. This section records why the first version was chosen and what was wrong with it.

**Step 18 decision.** Each role lists the roles its holders may give out and take away. An administrator edits the lists. Every list starts empty, so only administrators give out roles until one of them decides otherwise.

| Alternative | Why it was not chosen |
| --- | --- |
| Nobody changes their own roles | Stops one person acting alone. Two people can give each other what they want. |
| A second person approves each change | Slow for routine work. Two people working together could still approve each other. Step 19 brings approval back, tied to whoever is in charge instead of any second person. |

- **The list covers everyone.** It limits what Maya gives to anyone, so an accomplice does not help.
- **A policy uses the list.** The fact `request.role_givers` holds the roles that may give out the one being assigned. The default grant checks it, and a refusal can be explained like any other.
- **Only company-wide holders count.** Someone in Human Resources for one department cannot use the list.
- **The administrator role is never on a list.** The application and the database both refuse it.
- **Previews name the roles.** Changing a list shows who can now give out which role.

The accepted cost is upkeep, and waiting for an administrator whenever a role is not on the list. A list also limits which role is given, not where. If Lead is on it, Maya can appoint a lead of any project, including herself.

**Lists can chain.** If Human Resources may give out Lead, and Lead may give out Manager, Maya can make herself a company-wide Lead and then a Manager. The preview shows only the first link. This is why Step 20 replaced the lists.

## 10. Joining needs the nearest person in charge

**Step 19 decision.** Membership gives access as well as roles do. Someone who edits people could add themselves to Backend and Kiwi and read a restricted document. Joining a department or project now waits until the nearest person in charge approves.

| Joining | Who approves |
| --- | --- |
| A project | Its leads. With none, whoever is in charge of the department that runs it. |
| A department | Its managers. With none, those of the closest department above it that has any. |
| Neither has anyone | An administrator. |

- **Any one of the nearest people is enough.** Since Step 20, someone further up can step in. An administrator always can.
- **The rest of an edit is saved at once.** That includes a name, training and leaving a place. Only joining waits.
- **No detour for someone who could approve anyway.** If they also may edit people, the person joins directly.
- **The approver is worked out when they answer.** If the manager changes while a request waits, the new one decides.
- **A policy makes the decision.** The fact `request.in_charge` holds the nearest people in charge. Requirements still apply, so a manager without training cannot approve, and an administrator must.
- **Approving is a change like any other.** It has a preview, a confirmation and a check under the lock. The person who asked can take a request back.

The accepted cost is waiting. A manager who is away holds up everyone who wants to join until someone steps in. The rule also trusts that manager alone. If Omar agrees with Maya, she gets into Backend, which is his to share.

## 11. Give out roles with approval, and keep a history

**Step 20 decisions.** The right to give out a role belongs to a person. Only administrators have it at first.

**The right only shrinks.** Whoever may give out some roles can pass on the right to those roles or fewer. A change to someone's rights needs the right to every role it adds or takes away. Holding a role brings no right to give anything out, so a chain cannot reach a stronger role.

**One level above approves.** The current manager of Backend does not choose who manages Backend.

| Role | Who approves |
| --- | --- |
| Manager of a department | The managers of the closest department above it that has any |
| Lead or manager of a project | Whoever is in charge of the department that runs it |
| Any other role in a department or project | Whoever is in charge there, as for joining |
| A role across the company, or one with nobody above it | An administrator |

Someone who has the right and is the approver gives the role at once. Taking a role away needs the right to give it out and no approval, so that it can be quick.

**Stepping in.** Anyone in charge further up can answer in place of the nearest person. This is for a vacation or an illness. The system cannot know whether that is the reason, so it does not try to check. Such requests are listed apart as normally someone else's, the preview names the person being replaced, and the history shows it permanently. Someone higher up who adds a person directly still has to take that second step. Stepping in is a policy of its own, so an administrator can switch it off.

**Taking the right away does not cascade.** If Bob takes it from Maya, the people she passed it to keep it, and so do the people she gave roles to. A company would not want one departure to undo years of appointments.

| Alternative | Why it was not chosen |
| --- | --- |
| Everything that came from Maya ends | One change could remove access from many people who did nothing wrong. |
| Bob must decide about each person first | Nothing is overlooked, but taking the right away from Maya would have to wait. |

The accepted cost is that someone has to look. The history makes that possible. It can be filtered by person, which finds what they did and what they asked for, and each role or right still in effect has an Undo button.

**The history compares the company before and after each change.** It does not depend on the kind of change, so a new kind cannot be forgotten. Entries are saved in the same transaction as the change. They copy names, so they outlive the people they mention. Resetting the company clears them.

**The overview shows everyone's roles, rights and access to every document.** The same engine answers it. It and the history need the right to inspect access.

- **Requests outlive the right.** If Maya loses the right while a request of hers waits, the approver still decides.
- **The starting company has no entries.** The history cannot say who made Sally a manager.

## 12. Recording training is a right of its own

**Step 21 decision.** Whoever may record training may record it for everyone, including themselves. The risk is accepted when the right is given.

That holds only if the person giving the right knows it is included. It used to be a hidden part of managing people. It is now a separate right, `edit_attributes`, asked about one fact at a time. This policy covers training only. Section 15 covers every other fact. It has its own policy and appears by name in previews and in the overview. Human Resources has both by default, and an administrator can switch this one off alone.

| Alternative | Why it was not chosen |
| --- | --- |
| Nobody records their own | Two people can record it for each other. |
| The person's manager confirms | The manager does not know more about the training than Human Resources does. |

The accepted cost is that Human Resources can skip training for others, and renew their own. The history shows who recorded it. One limit comes from the default training requirement, which also covers administrative rights. Someone whose own record is missing cannot use this right at all, so another person has to record it for them first.

In a real company the training system would record completion with no person involved. The separate right allows that. An account that has only this right can change attributes and nothing else about a person.

## 13. Policies are written as sentences and confirmed as logic

**Step 22 decision.** An administrator writes a policy by filling in the blanks of a sentence. The confirmation shows the sentence and the logic it became, and the administrator approves or denies it there. A wrong policy is worse than one that cannot be written. Someone who is refused will say so, and someone with too much access may not.

A sentence says who can do what with which documents. Every blank is a list of choices.

| Sentence | Becomes |
| --- | --- |
| People with a role can … | A grant. The role counts in the document's project, in the department that owns it or one above, or across the company. |
| Members of … can … | A grant. The blank names a department or project, or whichever one the document belongs to. |
| Everyone can … | A grant. |
| Only people with a role can … | A requirement. It takes access away and gives none. |
| Only members of … can … | A requirement. |
| People with a record of … can … | A grant. |
| Only people with a record of … can … | A requirement. A yes-or-no record has to be yes, a choice one of those named, a number at least the one given, and a date today or later. |

| Alternative | Why it was not chosen |
| --- | --- |
| Build the conditions with AND, OR and NOT | It can express everything, and mistakes are easier to make and harder to see. |
| Start from ready-made templates only | Safe, but every new need would take a code change. |

**The logic shown is the logic that runs.** It is written from the stored conditions and never from the sentence. If the translation were wrong, the two would disagree on the screen. Every existing policy shows its logic the same way. The preview also lists who gains or loses access.

**The preview says why a policy gives someone nothing.** "Everyone can read restricted documents" sounds as if it opens them, and it changes nothing, because required rules always win. The preview names each required rule that still refuses someone the policy fits, and whom it refuses. The reasons could reveal who lacks training, so someone who may not inspect access does not get them.

The accepted cost is that some policies do not fit a sentence, such as one that needs a role and a record together. Two policies often solve this, one with "can" and one with "only". For the rest, the API still accepts any logic, and shows it before confirming.

- **"Only … can see" also limits reading and approving.** Whoever can use a document can see it, so limiting sight alone would hide nothing.
- **Leads and managers of a project approve for that project.** For a document that two projects share, a role in one does not approve on behalf of the other.
- **The same policy cannot be added twice.** Turning one copy off would otherwise appear to do nothing.
- **Policies do not reveal hidden documents.** Someone who may edit policies and may not inspect access sees neither the document’s name nor the policy’s, because the policy’s name contains it. They do see that the policy exists, whether it is on, and the rest of its logic.
- **The sentence follows new names.** It is stored with the policy, and its words are made from the current names. Renaming Kiwi also renames the policies about it. Entries in the history keep the old name. A policy sent as logic keeps the name it was given.
- **A policy is turned off, not deleted.** It can be turned on again, and the history stays complete. The exception is a policy that names something that is removed.
- **What an active policy names cannot be removed.** That goes for departments, projects, documents and facts, and the message says which policy to turn off first. Once it is off, both go together, the preview says so, and it takes the right to edit policies as well.

## 14. An approved request opens one document for one person

**Step 25 decision.** Someone who can see a document and cannot read it can ask for access. Approval makes an exception for that person and that document. It can get past a required rule if the approver has the authority to bypass required rules.

| Alternative | Why it was not chosen |
| --- | --- |
| Give the role or membership that would open it | It gives access to much more than the one document that was asked for. |
| Make every exception end on a date | Tolerable, and annoying for everyone who has to ask again. |

The accepted cost is that exceptions pile up. Nobody remembers one, and it stays when its holder leaves the project it was for. Three things work against that. Administration lists the exceptions a person may end, Review lists all of them, and the history shows who approved each one and which rules it goes past.

- **It bypasses only the rules that stood in the way when it was approved.** The preview names them, and an approval counts only for those rules with the logic they had then. If Sally later loses her training record, or an administrator adds another rule, she is refused again and has to ask again. When the logic of a bypassed rule changes, exceptions stop covering it, because nobody approved bypassing the new logic.
- **It covers reading.** Approving a document is done on behalf of a project, so that still takes a role.
- **The people in charge of the owner answer.** This is the order from Step 19. Someone's own document is theirs to share first, and then their managers'. An approver has to be able to see the document.
- **Bypassing takes a right of its own,** `bypass_rules`. Only administrators have it. A policy could give it to others, and the sample company has none. It once had one for department managers, switched off, which visitors did not understand. A request that would bypass a rule skips anyone without this right and goes to the next person who has it, or to an administrator.
- **Nobody answers their own request.** An administrator can, because there may be nobody else, and the history shows it.
- **A request ends once it is not needed.** If Henry waits for an exception and his training is recorded, he can read the document without one. The same change closes his request, and the history says why. No exception is left behind.
- **Everyone keeps sight of their own requests.** They can take one back even without any rights. If the document has been hidden from them since, the request no longer names it.
- **Asking never reveals a document.** Asking for a hidden document gets the same answer as asking for one that does not exist.
- **The explanation stays honest.** A bypassed rule is shown as not met, with an exception. It is never shown as met.

## 15. Each fact has its own recorders

**Step 26 decision.** Administrators define new facts about people, such as a security clearance, and policies can use them. A new fact starts with administrators only. They choose who else may record it. Someone who records training therefore gets no say over clearances.

| Alternative | Why it was not chosen |
| --- | --- |
| One right covers every fact | Whoever records training could give themselves a clearance. |
| Mark each fact as ordinary or sensitive | Every sensitive fact would depend on administrators, and someone has to judge each time which one a fact is. |

The accepted cost is work. Someone has to choose recorders for every fact and keep the list current when people leave or change jobs. If nobody does, administrators end up recording everything. Review lists who may record what.

- **A recorder can record the fact for everyone, including themselves.** That follows Step 21. The risk is accepted when the recorder is chosen.
- **A recorder cannot choose others.** Only someone who may define facts can.
- **People see only the facts they may record.** Everyone also sees what is recorded about themselves. An edit names only what changes, so nobody clears a record that they were never shown.
- **No record is not the same as no.** Both fail a rule, and the explanation says which it was. A new "Only" policy therefore refuses everyone until their record exists, and the preview names them first.
- **A fact is yes or no, one of several choices, a number or a date.** The type cannot change later, because nothing says what an old value would mean as another type.
- **A choice stays while someone has it on record or a policy names it.**
- **Removing a fact never changes access to a document.** An active policy that uses the fact or says who may record it blocks the removal, as section 13 describes. Every record of the fact goes with it, and the preview says how many.
- **A number has one form.** 5.0 is stored and compared as 5, and a number may have up to 15 digits, at most six of them after the decimal point.

## 16. The map shows every way to a document

**Step 27 decision.** A map puts one person in the middle, with lines through what they hold to each document they can see. Pointing at a line says why it allows or refuses something. Selecting a document hides everything except the paths to it. Selecting a department, project or role leaves only the person, that box and one sentence.

| Alternative | Why it was not chosen |
| --- | --- |
| Show only the map | With many documents, one path is hard to follow. |
| Show only the path to one document | It answers one question at a time and never shows the whole of someone’s access. |

The accepted cost is work and crowding. This is the largest screen, it has to agree with every decision, and it gets tall for someone who can see dozens of documents.

- **The map asks the engine and does not interpret policies.** To find out what a policy depends on, it asks the same policy about the same person with only one connection left. A policy that still matches gets a line from that connection. New kinds of policies therefore need no change here.
- **A line that would work is shown as refused.** When a policy matches and a required rule refuses, the line is red and dashed, and names the rule. It says separately when information is missing.
- **Several connections together.** If no single connection is enough, each one that matters gets a line that names the others. If a single one is enough, longer combinations are left out.
- **What is recorded about a person is not a connection.** A policy that depends only on training gets a line straight from the person, like a public document.
- **A role that leads nowhere stays on the map.** It shows that holding a role gives nothing by itself.
- **Everyone sees their own map.** Seeing someone else’s takes the right to inspect access. Only then does the map say how many documents are hidden.

**Explanations do not name hidden documents.** An explanation lists every policy, including those that do not apply, and a policy’s name can contain a document. Until this step, that could reveal a hidden document’s name. Such a policy is now left out of the explanation if it does not apply, and loses its name if it does. This recognizes policies whose logic names the document. A name that someone typed for an unrelated policy is not checked.

## 17. The visitor stands outside the company

**Step 29 decision.** The top menu belongs to the real person using the site. Everything below it on an employee’s page belongs to that employee. The visitor can also edit the company directly, whatever its employees may do.

- **The visitor is not an employee.** No policy is asked about them, they appear in no list of people, and they have no documents. The reserved name `visitor` in the `View-As` header stands for them. It adds no access that they did not have, because whoever holds a simulation’s id could already act as its administrator.
- **Nothing waits for approval.** Someone who joins a project or gets a role from the visitor has it at once.
- **Requests stay with the employees.** Edit company does not list them. Answering one is the job of whoever is in charge, on their own page. The visitor can end an exception that came of one.
- **The company’s name is only a name.** The visitor and administrators can change it. No policy can use it, so renaming the company changes nobody’s access.
- **The change itself is the same.** It gets the same preview, needs the same confirmation and appears in the history under “You”.
- **The company still has to make sense.** It keeps at least one administrator, departments cannot form a circle, and the limits of the demo apply.

## 18. Every place keeps a head

**Step 30 decision.** A department’s head is its manager and a project’s head is its lead. The last one cannot leave until someone else has the role.

| Choice | Cost |
| --- | --- |
| The last head stays until there is another (chosen) | Removing them takes two changes, and someone who may give out the role has to make the first. |
| The place stays vacant and the next person up covers | Nobody may notice the vacancy, and one person collects more and more places. |
| The next person up becomes the head by themselves | Someone gains access that nobody decided to give them. |

- **It holds for every change.** Taking the role away and removing the person are both refused, for the visitor and administrators too. The check runs again under the lock, so two heads cannot leave at the same moment.
- **Asking is not enough.** Someone whose role still waits for approval is not the head yet.
- **A vacancy that already exists stays allowed.** Companies saved before this step can have one. The next person up covers it, and once it is filled it stays filled.
- **The head does not have to be a member.** The first page lists them first either way.

The accepted cost shows when someone has to go at once. Maya may remove people, and not Omar while he is the only manager of Backend. An administrator has to name another head first, perhaps themselves. That person then has the head’s access until a permanent one is chosen, and the history shows both changes.

## 19. Departments and projects can be added and removed

**Step 31 decision.** A new department or project needs a head from the start. The head can be someone temporary and be changed later.

- **The head joins it.** A project’s documents are for its members, so a lead from outside could approve and not read.
- **Choosing the head needs the usual approval.** Adding a place takes the right to edit the organization, the right to give out the role and a position above the new place. Otherwise adding a department would be a way around Step 20.
- **Only an empty place can be removed.** Departments, projects and documents inside it move or go first, because the system would only be guessing where they belong. Members, roles and requests go with it. An active policy that names it has to be turned off first.
- **No two places share a name.** A preview names the places that someone gains or loses, so two called Backend would look like one.
- **Limits.** A company has at most 24 departments, 15 projects and six departments inside each other.

## Acceptance examples

These are acceptance targets. The Java tests now cover decision logic, hierarchy, persistence and the API. The interface shows decisions, changes and the history. Use the same input and policy snapshot in both modes.

| Scenario | Expected outcome |
| --- | --- |
| Two independent grants match and all requirements pass | Permit. Standard may stop at the first match. Explain shows both. |
| One of those grants is removed | Permit through the remaining grant. |
| No grant applies | Deny by default. |
| One grant is indeterminate and a second grants access | Permit if mandatory requirements pass. |
| A mandatory training record is missing and a grant matches | Deny. Report the missing record. |
| Two requirements fail and a third is indeterminate | Deny. Report all three findings and distinguish their causes. |
| Two employees have identical policy-relevant attributes but different names | For the same action, resource and context, they get the same result unless a policy explicitly distinguishes them. |
| An administrator changes the selected employee’s job responsibilities | On the next evaluation, the interface and action reflect the new policies or attributes without a code change. |
| Sally belongs only to Backend under Engineering. A grant requires Engineering membership. | The grant matches by inheritance. A grant requiring membership in sibling Hardware does not match. |
| A mandatory Engineering training check applies to Sally through Backend. Her training record is missing. | Deny even if her independent project membership supplies a grant. |
| Backend moves from Engineering to Operations. Sally has no other link to Engineering. | The next evaluation sees Operations instead of Engineering. Her project memberships are unchanged. |
| Backend moves and Sally also belongs directly to Engineering. | Her direct membership remains. Explain mode can show that independent reason. |

## Measurements

[Step 28](measurements.md) compares both modes with 10, 100 and 1,000 policies, for the engine alone and for whole requests.
