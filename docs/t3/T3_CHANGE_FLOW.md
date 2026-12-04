# T3 change and review flow

Use this reusable prompt to implement one small change with Codex and an
independent Claude Opus 5.5 review before opening a draft PR.

## Start a session

In a Codex thread for this project, send:

```text
Read docs/t3/T3_CHANGE_FLOW.md and run its workflow for this change:

Change: <describe one small change>
Acceptance criteria: <describe the expected behavior>
Branch: feat/<short-name>
```

Replace the placeholders before sending. Reading this file alone does not start
the workflow. If the change description is missing, ask for it before creating
a thread or worktree.

## Create the implementation thread

Start one new top-level Codex thread through T3's `t3_thread_launch` with:

- `workspaceStrategy.type`: `worktree`
- `workspaceStrategy.baseRef`: `origin/main`
- `workspaceStrategy.startFromOrigin`: `true`
- `workspaceStrategy.branch`: the supplied branch name

Use Codex for the new thread. Read `orchestrator_capabilities` to resolve the
available provider/model if needed. If no branch name is supplied, derive a
short `feat/` branch name from the change.

Read this file before launching and include the complete workflow below, the
change description, and acceptance criteria in the new thread's initial
message. Uncommitted files are not copied into a new worktree, so do not rely
on the new thread being able to read this file. Let T3 create the checkout;
do not create a worktree in the shell.

Return the new thread's link so the user can follow its progress.

## Workflow for the new Codex thread

1. Read applicable repository instructions. Record the starting commit SHA as
   the review base. Implement the requested change, run the relevant checks,
   and commit. Do not create additional implementation agents.

   Write commit messages that describe the actual change directly, including
   commits made after delegated review. Do not use prefixes such as
   `Address review:` or imply that delegated findings are PR comments.
   For example, use `Update supported runtime and preserve shared IDE settings`.

2. Call `orchestrator_capabilities` once before the first `delegate_task`.
   Launch an independent Claude Opus 5.5 review using T3 `delegate_task` with:
   - `target.providerInstanceId`: `claudeAgent`
   - `target.model`: `claude-opus-5-5`
   - `isolation`: `shared`
   - `role`: `review`

   If that provider or model is unavailable, report the limitation instead of
   substituting another model without asking.

3. Supply a self-contained review brief: requirements, acceptance criteria,
   base commit SHA, exact head commit SHA, and validation results. Ask Claude
   to inspect the code independently, make no edits, and report actionable
   findings with file/line references, impact, and the reviewed SHA. Require
   an explicit statement when no actionable findings remain. The reviewer
   receives only its supplied task, not the parent conversation.

4. Wait for the review before changing the shared checkout. Follow the
   delegated task's returned `next` instructions; do not poll a running task.
   Assess every finding. Fix valid findings, retest, and commit using the
   commit-message guidance in step 1. Explain any
   rejected findings with concrete reasoning.

5. Launch a fresh `delegate_task` for each review round, including each new
   head SHA. Include the original brief, prior findings, responses, and any
   unresolved objections. Do not reuse the previous review through
   `t3_thread_send`. Continue until no actionable findings remain. If an
   unresolved disagreement or external blocker prevents completion, report
   it to the user instead of claiming the review passed.

6. After the final head SHA has a clear review and relevant checks pass,
   push the branch and open a draft PR against `main`. Include the problem,
   resulting behavior, validation results, and reviewed SHA. Use T3 PR tools
   when available and ensure the PR is linked to the implementation thread.

7. Return the PR link, head SHA, reviewed SHA, and current CI status. If CI
   is still running, report it as pending. Leave the PR as a draft and leave
   merging to the user.
