---
name: template-skills
description: "Use at the start of any task in this repository, and whenever a row in the docs/AGENT-NOTES.md skill table matches what you are about to do. Claude Code loads this repository's skills from plugins; this pointer says where other agents find the same SKILL.md folders."
---

# Where the skills live

In Claude Code, the skills come from the plugins in `.claude/settings.json`,
named `plugin:skill`. Every other agent reads the files directly.

1. Find the row in the "Which skill" table in `docs/AGENT-NOTES.md`.
2. Open `.claude/skills/<skill-name>/SKILL.md` here if the folder exists.
   If not, open the same path in the template,
   `github.com/bhwilkoff/UniversalAppTemplate`.
3. Follow it. Read its `references/` files when it points to them.

Do not copy skills into this folder or into `.claude/skills/`.
