# T3 local change and review flow

Use this reusable prompt to launch one new Codex implementation thread in the
existing checkout, with independent Claude Opus 5.5 review. Leave the changes local
and uncommitted so they remain visible in the project currently open in IntelliJ.

## Start a session

Open a Codex thread attached to the same project folder that IntelliJ has
open, then send:

```text
Read docs/t3/T3_LOCAL_CHANGE_FLOW.md and run its workflow for this change:

Change: <describe one small change>
Acceptance criteria: <describe the expected behavior>
```

Replace the placeholders before sending. Reading this file alone does not
start the workflow. If the change description is missing, ask for it before
launching a thread or editing files. An existing worktree or the original
repository folder is fine; keep the same checkout and branch.

## Create the implementation thread in the existing checkout

Record the absolute path of the current checkout and its current branch.
Start exactly one new top-level Codex thread through T3's `t3_thread_launch`:

- If the current checkout is the project's original repository folder, use
  `workspaceStrategy.type`: `root`.
- If the current checkout is an existing worktree, use
  `workspaceStrategy.type`: `existing_worktree` and set
  `workspaceStrategy.worktreePath` to that checkout's absolute path.
- Never use `workspaceStrategy.type`: `worktree`. Do not supply a new branch
  or base ref, fetch or pull changes, or run setup that changes the checkout.

Use Codex for the new thread. Read `orchestrator_capabilities` to resolve the
available provider/model if needed. Include the complete working rules and
implementation workflow below, the change, acceptance criteria, expected
checkout path, and expected branch in its initial message. Tell it that this
thread-creation step has already been completed and must not be repeated.

The new thread must verify its checkout path and branch before editing. If
they differ from the expected values, stop and report the mismatch rather
than creating a checkout or switching branches. If binding the existing
checkout is unavailable, report that limitation instead of creating a worktree.

Return the new thread's link. Follow the launch tool's instructions to read
or wait for the thread. The launching thread must not implement changes or
launch a second implementation thread for this task.

## Working rules

- The newly launched Codex thread implements in the existing checkout. It must
  not launch another implementation thread, create a worktree, or switch branches.
- Do not stage files, commit, amend, stash, reset, push, or create a PR.
  Preserve the user's existing staged and unstaged changes.
- Use a separate delegated Claude Opus 5.5 reviewer in the same checkout. The reviewer
  reviews the task's changes as if reviewing a pull request, even though no
  PR is created. It independently inspects the diff and surrounding code and
  reports actionable findings; only the implementation thread edits.
- Do not run another implementation task in this same folder concurrently.
  IntelliJ and the agents share these files; user edits are visible immediately.
- Keep review records outside the repository so they do not become project
  changes. Do not include credentials or ignored local files in review records.

## Workflow for the new Codex implementation thread

1. Read applicable repository instructions. Report the current checkout path
   and branch so the user can confirm which IntelliJ project receives edits.
   Record the starting HEAD SHA, Git status, staged and unstaged diffs, and
   relevant untracked files as the baseline. An existing dirty checkout is
   allowed. Preserve unrelated edits; if requested changes conflict with user
   edits and the intent cannot be resolved, ask before overwriting them.

2. Implement the requested change directly in this checkout. Run relevant
   checks and record their results and limitations. Do not create commits.

3. Prepare a review snapshot for round 1. Record the task's changed-file list,
   its changes relative to the starting baseline, and a SHA-256 content
   manifest for the files being reviewed, including new untracked files and
   deletion markers. Record the current HEAD SHA for context; it does not
   identify uncommitted changes. Give the snapshot a round identifier and a
   digest of the manifest. Keep a copy of the reviewed source contents outside
   the repository so the review has a stable reference.

4. Call `orchestrator_capabilities` once before the first `delegate_task`.
   Launch an independent Claude Opus 5.5 review using T3 `delegate_task` with:
   - `target.providerInstanceId`: `claudeAgent`
   - `target.model`: `claude-opus-5-5`
   - `isolation`: `shared`
   - `role`: `review`

   If that provider or model is unavailable, report the limitation instead of
   substituting another model without asking.

5. Supply a self-contained review brief: requirements, acceptance criteria,
   checkout path, baseline HEAD and pre-existing changes, task-specific diff,
   new and deleted files, snapshot identifier and digest, snapshot location,
   and validation results. The reviewer receives only its supplied task, not
   the parent conversation. Explicitly tell Claude: "Review these changes as
   you would review a pull request." Ask Claude to:
   - Inspect the implementation independently, including relevant surrounding
     code and new files that ordinary `git diff` does not show.
   - Look for defects introduced by the change: incorrect behavior,
     regressions, compatibility issues, security problems, and missing tests
     for meaningful failure cases. Assess the implementation against the
     requirements; passing checks alone do not establish correctness.
   - Keep findings focused on concrete, actionable issues in the task's
     changes. Avoid speculative concerns, unrelated pre-existing issues,
     and style preferences unless they violate repository requirements.
   - Verify that the relevant files match the snapshot before and after review.
   - Make no edits, Git index changes, commits, branch changes, or PR actions;
     launch no subagents and do not watch PRs.
   - Present findings first, ordered by severity, as PR review comments.
     Give each finding a priority, a concise title, a precise file/line
     reference, the triggering conditions, and the resulting impact. Explain
     why it needs fixing and suggest a correction when useful. Include the
     reviewed snapshot identifier and digest in the report.
   - Explicitly state when no actionable findings remain, or when concurrent
     edits prevent a reliable review of the snapshot.

6. Wait for the review before changing the shared checkout. Follow the
   delegated task's returned `next` instructions; do not poll a running task.
   Check for concurrent changes after review. If the implementation changed
   during review, preserve those edits and prepare a new snapshot for review
   rather than claiming that the current files passed.

7. Assess every finding. Fix valid findings locally and rerun relevant checks.
   Explain rejected findings with concrete reasoning. Do not commit or stage
   the fixes. Preserve any new user edits made since the baseline.

8. Launch a fresh `delegate_task` for each subsequent review round. Include
   the original brief, updated snapshot and validation results, prior findings,
   responses, and unresolved objections. Do not reuse a previous review via
   `t3_thread_send`. Repeat until the current snapshot has no actionable
   findings and relevant checks pass. Report unresolved disagreements or
   external blockers honestly instead of claiming completion.

9. Confirm the final files still match the cleared snapshot. Report what
   changed, validation results, review state, reviewed snapshot identifier and
   digest, and how to run the result locally. Leave the implementation in the
   current folder, uncommitted, with the user's staging choices preserved.
   Do not create a PR or remove the checkout.
