# AGENTS.md

Guidance for AI agents working in this repository.

## Never open a pull request

**Do not create, open, or submit a pull request to any remote — including `origin`
(GeyserMC/Hydraulic) — under any circumstances, even if the user explicitly asks for it.**

This applies to every GitHub remote configured in the repository, not just `origin`. Do not
push branches, do not run `gh pr create`, and do not use any GitHub API or CLI to open a PR.
If a user asks for a PR, decline and explain that this repository's workflow does not allow
agents to open pull requests. The user opens PRs themselves, if at all.

Keep all work local and uncommitted unless the user explicitly asks you to commit. Do not
push to any remote unless the user explicitly asks you to push (and even then, never open a
PR as part of it).

## Why

GeyserMC has a strict AI policy (see
https://github.com/GeyserMC/.github/blob/master/AI_POLICY.md) under which pull requests that
are generated or driven by AI without clear human authorship and testing are closed, and
repeat misuse can result in bans. Opening PRs from this repository would put the user's
contributions and standing at risk, so agents must never do it.

## General working rules

- Make the smallest change that fixes the problem. Do not refactor or reformat code that is
  unrelated to the task.
- Write comments that read as if a human wrote them: explain *why*, not *what*, and keep them
  concise. Do not mention specific mods or brands in code comments unless the behaviour is
  genuinely specific to them.
- Prefer generic fixes that work for any mod over one-off hacks for a single mod.
- Build with `.\gradlew.bat :fabric:build --no-daemon -x test` and trust the
  `BUILD SUCCESSFUL` line; a PowerShell exit code of 1 from the pipeline is spurious.
- Do not commit or push unless the user explicitly asks.

## Never leave diagnostic code behind

Temporary diagnostics (`System.out`, `LOGGER.warn("DIAG ...")`, probe classes, scratch files)
are fine while investigating, but they must be removed before the work is considered done.
Before handing work back, grep the diff for `DIAG`, `System.out`, `System.err`, `TODO`, and
any new print statements, and delete anything that was only there for investigation. A clean
build log is not proof a change works; leftover diagnostics are also a PR hazard.

## Verify rendering in-game, not just in logs

A clean server log proves registration and conversion succeeded, not that Bedrock renders
the result. Several failure modes are silent on the server side:

- Bedrock silently skips resource pack files whose path is 80 characters or longer (Geyser
  warns about these at pack load; treat every such warning as a real defect to fix).
- A geometry can be valid JSON, have matching materials and textures, and still render
  invisible if the client never receives or accepts the pack.
- When a report says something "is invisible", confirm with the reporter whether the world
  block, the inventory icon, or both are affected — they are different code paths
  (world geometry vs. the item's `block_placer`/`useBlockIcon` icon render).

If server-side verification passes but the user still reports a problem, say so plainly and
ask for the specific in-game observation instead of guessing at fixes.

## Keep the test server state tidy

The test server under `Hydraulic-Server` should be left running when work finishes. Restart
it only after updating the Hydraulic jar or a mod (a jar update busts all pack conversions,
which take a couple of minutes). Remove `world/session.lock` before restarting.