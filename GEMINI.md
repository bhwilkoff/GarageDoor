@./AGENTS.md
@./docs/AGENT-RULES.md

## Gemini

This repository's facts live in `AGENTS.md` and the shared method in
`docs/AGENT-RULES.md`, both imported above. Edit those, not this one. Only
notes that apply to Google's agents alone belong here.

- **Loading.** Gemini CLI reads this file and expands the imports.
  Antigravity reads `AGENTS.md` and this file on its own, but not
  `docs/AGENT-RULES.md`: open it at the start of a session. Read a
  platform's page in `docs/platforms/` before you touch that platform.
- **Trust.** Gemini CLI loads neither this file nor the skills until the
  person trusts the folder. If you were started without these
  instructions, say so and ask them to trust it.
- **Skills** come from Claude plugins here; `.agents/skills/template-skills`
  says how other agents find and load them.
- **Memory.** "What to write down" in `docs/AGENT-RULES.md` applies. A rule
  for the whole project goes in `AGENTS.md` under "Rules true only here",
  never in this file. A personal correction goes in your private project
  memory, each with a "Why" line.
