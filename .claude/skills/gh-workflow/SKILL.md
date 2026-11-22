---
name: gh-workflow
description: Git/GitHub workflow for this project — create a feature branch before starting work on an OpenSpec change, commit finished work (in particular after completing tasks in that change), review pull requests, and address review feedback left on your own PR (fixing relevant remarks, replying with reasoning to the rest), following CONTRIBUTING.md conventions (Conventional Commits, branch naming) and the OpenSpec change name, always with explicit user confirmation before committing, submitting a PR review, or replying to a comment. Uses the `gh` CLI for GitHub-facing operations. Use when the user wants to start an OpenSpec feature, commit, wrap up a change, open a PR, review a PR, resolve/address PR review comments, or otherwise touch git/GitHub.
---

# gh-workflow

Git/GitHub workflow for Task Syncronizer. Covers the git/GitHub touchpoints of working an [OpenSpec](../../../openspec/) change: branching off before work starts, committing when (part of) it is done, opening the pull request, and reviewing pull requests — all following [CONTRIBUTING.md](../../../CONTRIBUTING.md)'s conventions, and using `gh` for anything that talks to GitHub.

This skill is the single home of this project's pull-request rules: CONTRIBUTING.md delegates them here rather than restating them, so a rule change lands in this file.

## When to use
- The user is about to start (or resume) work on an OpenSpec change and needs a branch.
- The user just finished implementing (some or all of) an OpenSpec change and wants to save progress.
- The user is about to open a PR and needs the project's PR rules (scope, verification gate, description).
- The user asks to commit, wrap up a feature, open a PR, review a PR, address/resolve review comments on their own PR, or check PR/CI status.

## Branch workflow (before starting work on a feature)

> **Exception — planning artifacts need no branch.** Committing an OpenSpec change's
> proposal/specs/design/tasks (`openspec/changes/<name>/`) goes straight to `main`: those
> artifacts break nothing and need no PR review, and a branch would pull other concurrent
> sessions' uncommitted edits along with it. Branch only for **implementation** work — the
> steps below start there. Confirmation before the commit itself is still required.

1. **Identify the OpenSpec change.** The change name is the feature identifier in the OpenSpec framework (the directory name under `openspec/changes/<name>/`, already kebab-case). Get it from conversation context or `openspec list --json` if ambiguous.

2. **Check the working tree first.** Run `git status`. If there are uncommitted changes that don't belong to a branch yet, stop and ask what to do with them — never silently carry them onto the new branch or discard them.

3. **Derive the branch name from CONTRIBUTING.md's convention, anchored on the OpenSpec change name:**
   - Format: `<type>/<change-name>` — reuse the change's own kebab-case name as the `<short-description>` so the branch traces 1:1 back to `openspec/changes/<change-name>/`. Don't invent a different slug.
   - `<type>` follows Conventional Commits types (`feat`, `fix`, `refactor`, ...) — default to `feat` for new-capability changes; infer otherwise from the change's proposal, or ask if it's unclear.
   - Example: change `jira-adapter` → branch `feat/jira-adapter`.

4. **Check for an existing branch first** — `git branch --list "*<change-name>"` (local) and `git ls-remote --heads origin "*<change-name>"` or `gh pr list --head <branch>` (remote). If one already exists for this change, switch to it instead of creating a duplicate.

5. **Create and switch**, branching off `main` (per CONTRIBUTING.md — pull latest first if `main` is stale):
   ```bash
   git switch -c <type>/<change-name> main
   ```
   Announce the branch name before creating it. This step is local and reversible, so it doesn't need the same explicit go-ahead as a commit — but if `main` isn't the current base (e.g. mid-stack work), confirm the base branch with the user first.

6. **Report.** Confirm the branch created/switched to, and that it's ready for `openspec-apply-change` work.

## Commit workflow

1. **Check state before drafting anything.**
   - If the work belongs to an OpenSpec change, run `openspec status --change "<name>" --json` and/or read the change's `tasks.md` to see which tasks are `- [x]` vs `- [ ]`.
   - Committing mid-change (not all tasks done) is fine — just say so in the summary so the user knows the commit is partial progress, not a finished feature.

2. **Inspect the actual diff — never guess from memory.**
   - `git status` for modified/untracked files.
   - `git diff` and `git diff --staged` to read what changed.
   - Stage files by name (`git add <path> ...`) — never `git add -A` / `git add .`, so nothing unintended (build output, scratch files, secrets) rides along.
   - If anything in the diff looks like a secret, token, or credential, stop and flag it instead of staging it (CONTRIBUTING.md: no secrets in commits).

3. **Draft the commit message per CONTRIBUTING.md.**
   - [Conventional Commits](https://www.conventionalcommits.org/): `<type>: <summary>` with `feat`, `fix`, `refactor`, `docs`, `test`, or `chore`.
   - One logical change per commit — if the diff mixes unrelated concerns, propose splitting into separate commits rather than one grab-bag commit.
   - Body explains *why*, only when it's not obvious from the diff — not a restatement of *what* changed.
   - Optionally reference the OpenSpec change name for traceability, e.g. `feat: implement flyway baseline migration (project-bootstrap)`.

4. **Always ask for explicit permission before committing.** Never run `git commit` unprompted — not even when every task in the change is marked done. Present:
   - The exact files that will be staged
   - The exact commit message (type, summary, body if any)

   and wait for explicit confirmation before running anything. A "looks good" on the diff earlier in the conversation is not confirmation to commit.

5. **Execute — `git` for the commit itself, `gh` for anything GitHub-facing.**
   - `gh` has no `commit` subcommand; the commit itself is `git add <files>` + `git commit -m "..."`.
   - Use `gh` for everything that talks to GitHub: `gh auth status` (confirm authenticated), `gh repo view` (confirm remote/repo), `gh pr create` / `gh pr status` / `gh pr checks` if the user wants a PR opened or inspected.
   - A commit approval is not a push or PR approval — after committing, ask separately whether to push and/or open a PR via `gh pr create`.

6. **Report the result.** Show the new commit (`git log -1 --oneline`) and ask what's next (push, PR, continue with more tasks).

## PR creation workflow

Everything CONTRIBUTING.md used to say about pull requests lives here — that document now just points at this skill.

1. **Check the PR's scope before anything else.** A PR stays small and confined to a single feature or a single fix. Inspect the branch's full diff against `main` (`git diff main...HEAD --stat`, then read the interesting parts). If it mixes unrelated concerns, say so and propose splitting it into separate branches/PRs rather than opening one grab-bag PR.

2. **Run the verification gate — actually run it, don't assume.** Before opening a PR, `./gradlew build` and `./gradlew test` must pass, established by executing the commands and reading their output (see the `verification-before-completion` skill). A remembered green run from earlier in the session does not count if the tree changed since. If either fails, fix it (or report it) — never open the PR on a red build.

3. **Check the change-specific obligations that apply to this diff:**
   - **New connector?** It must implement the core connector contract (D8, see [docs/sync-platform-requirements-v2.0.md](../../../docs/sync-platform-requirements-v2.0.md)) and ship tests — see the `add-tracker-adapter` skill.
   - **New code at all?** Tests are written before the implementation (`test-driven-development`), and any bug fixed in the branch was traced to its root cause rather than patched at the symptom (`systematic-debugging`, `root-cause-tracing`). If the branch violated that, say so plainly in the PR description instead of hiding it.
   - **OpenSpec change?** Check `tasks.md` — if tasks remain open, the PR description must state that it is partial progress.

4. **Draft the PR title and body.**
   - Title: same Conventional Commits shape as the commit messages (`feat: ...`, `fix: ...`), naming the OpenSpec change where one applies.
   - Body: *what* changed and *why*, plus links to the related tasks — the OpenSpec change directory (`openspec/changes/<change-name>/`) and any issue/ticket the user names.
   - No secrets, tokens or credentials in the description (CONTRIBUTING.md's review rule applies to PR text, not just code).

5. **Always ask for explicit permission before opening the PR.** Present the target base branch, the head branch, the exact title, and the exact body, then wait for confirmation. A commit approval is never a PR approval. Once confirmed:
   ```bash
   git push -u origin <branch>            # only if the branch isn't pushed yet — ask for this too
   gh pr create --base main --head <branch> --title "<title>" --body "<body>"
   ```

6. **Report the result.** Link the PR (`gh pr view --web` prints the URL), show `gh pr checks <number>` once CI starts, and ask what's next.

## PR review workflow

1. **Identify the PR.** Get the PR number from the user, or run `gh pr list` to disambiguate if they only named a branch or feature. Confirm the target before doing anything else.

2. **Fetch context via `gh`:**
   - `gh pr view <number>` — title, description, base/head branch, status.
   - `gh pr diff <number>` — the actual diff.
   - `gh pr checks <number>` — CI status; flag failing or pending checks to the user before recommending approval.

3. **Delegate the actual code analysis to the `code-review` skill**, passing the PR number as target (and effort level if the user specified one). This skill owns the git/gh mechanics (finding, fetching, submitting) — `code-review` owns judging the diff. Don't hand-roll review logic here.

4. **Offer to post the individual findings as inline PR comments.** If `code-review` surfaced findings, present them and ask whether the user wants them published as inline comments on the diff (e.g. by re-invoking `code-review` with `--comment`, or via `gh api repos/<owner>/<repo>/pulls/<number>/comments` per finding: file, line, body). This is separate from the overall verdict in step 6 — posting findings is optional and non-blocking even if the user later chooses to just comment/approve without them. Always get explicit confirmation of which findings to post before sending anything — same gate as the commit and verdict steps.

5. **Decide the verdict together with the user.** Present the `code-review` findings and a proposed verdict (approve / request changes / comment-only) with a draft review body. Never decide or word the verdict silently — this mirrors the commit-message confirmation gate.

6. **Always ask for explicit permission before submitting.** Never run `gh pr review` unprompted, even when findings are clearly clean or clearly broken. Present the verdict and body text and wait for explicit confirmation, then submit:
   ```bash
   gh pr review <number> --approve -b "<summary>"
   gh pr review <number> --request-changes -b "<summary>"
   gh pr review <number> --comment -b "<summary>"
   ```

7. **Report the result.** Confirm what was submitted (inline findings, verdict, or both) and link the PR; ask what's next.

## PR feedback resolution workflow (addressing comments left on your own PR)

1. **Identify the PR.** Same as above — get the PR number from the user or `gh pr list`, confirm the target.

2. **Fetch the existing comments via `gh`:**
   - `gh api repos/<owner>/<repo>/pulls/<number>/comments` — inline, file/line-anchored review comments.
   - `gh pr view <number> --comments` (or `gh api repos/<owner>/<repo>/issues/<number>/comments`) — general PR conversation comments not tied to a line.
   - Note each comment's id, author, file/line (if inline), and body — needed later to reply in-thread.

3. **Analyze each comment against the current code.** Read the referenced file/line (or the relevant code if it's a general comment) to judge whether the remark is still valid, already addressed, or not applicable — don't take the comment's premise at face value.

4. **For relevant remarks, implement the fix.** Edit the code as the remark requires, then fold the fix into the existing **Commit workflow** above (draft message, present staged files, get explicit confirmation before `git commit`) — don't bypass that gate just because the change originated from a review comment.

5. **For remarks that don't need a code change, draft a reasoned reply — don't just dismiss it.** Explain concretely why no change is needed (e.g. cite the behavior, existing test, or design constraint that already covers it). Present the draft reply text to the user for each such comment.

6. **Always ask for explicit permission before posting any reply.** Never post via `gh` unprompted. Once confirmed, reply in-thread so it stays attached to the original comment:
   ```bash
   gh api repos/<owner>/<repo>/pulls/<number>/comments/<comment_id>/replies -f body="<reply>"   # inline review comment
   gh pr comment <number> -b "<reply>"                                                          # general conversation comment
   ```

7. **Report the result.** Summarize per comment: fixed (with the commit it landed in), answered without a change (with the reasoning given), or still open pending user input.

## Guardrails
- Branch name is always `<type>/<change-name>`, where `<change-name>` is the OpenSpec change's own kebab-case name — never a freehand slug, so the branch stays traceable to `openspec/changes/<change-name>/`.
- Never create a branch on top of uncommitted changes without asking what to do with them first; never discard uncommitted work.
- Reuse an existing branch for the change instead of creating a duplicate.
- Never commit without the user explicitly confirming the message and file list, even mid-loop during an `openspec-apply-change` session.
- Never use `git add -A` / `git add .` — stage named files only.
- Never push or run `gh pr create` as a side effect of a commit approval — those need their own explicit ask.
- Never commit if the diff looks like it contains a secret or credential — flag it instead.
- Follow CONTRIBUTING.md's commit format (Conventional Commits) for commit messages.
- If an OpenSpec change is fully done, mention that archiving is available (`openspec-archive-change` skill) — don't archive as part of this skill, that's a separate action with its own confirmation.
- Never open a PR without having actually run `./gradlew build` and `./gradlew test` and read their output — a green run from before the last edit does not count.
- Never run `git push` or `gh pr create` without an explicit ask of its own; a commit approval covers neither.
- Keep a PR to one feature or one fix — propose a split instead of opening a mixed-concern PR.
- No secrets, tokens or credentials in a PR title or body, same as in code and commits.
- Never run `gh pr review` (approve/request-changes/comment) without the user explicitly confirming the verdict and body text — same rule as commits.
- Never post individual `code-review` findings as inline PR comments without the user explicitly confirming which findings to send — same rule as commits and verdicts.
- Delegate actual code analysis to the `code-review` skill; this skill only owns identifying, fetching, and submitting via `gh` — don't duplicate review logic here.
- Never recommend approving a PR with failing or pending CI checks without flagging that to the user first.
- When addressing review feedback: never assume a comment is invalid without reading the referenced code first, and never post a reply (fix commit or reasoned answer) without the user explicitly confirming its content — same rule as commits and verdicts.
