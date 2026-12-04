# T3 workflows

Choose one prompt, replace the placeholders, and send it in a Codex thread.
Both flows create a new implementation thread with independent Claude Opus 5.5 review.

## Local changes

Works in your current folder and branch. No new worktree, commits, or PR.
Open the launching thread in the same folder as IntelliJ.

```text
Run @docs/t3/T3_LOCAL_CHANGE_FLOW.md

Change: <what to build or fix>
Acceptance criteria: <expected behavior>
```

Run only one implementation task at a time in this folder.

## Separate worktree and draft PR

Creates a branch and worktree from origin/main, implements, tests, reviews,
commits, and opens a draft PR. You review and merge.

```text
Run @docs/t3/T3_CHANGE_FLOW.md

Change: <what to build or fix>
Acceptance criteria: <expected behavior>
Branch: feat/<short-name>
```

Branch is optional. Open the new worktree in IntelliJ to run its code.
