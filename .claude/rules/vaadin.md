---
paths:
  - "src/main/java/**/flow/**"
  - "src/main/frontend/**"
  - "src/main/resources/META-INF/resources/**/*.css"
  - "src/test/java/**/flow/**"
---

# Vaadin Flow: use the `vaadin-skills` MCP tools

The project is on Vaadin **25.4** (`vaadin.version` in `pom.xml`).

- Before writing Flow code, call `get_vaadin_primer` and `get_new_apis` for version `25.4`; API
  added after the model's training data is API it cannot know it is missing.
- Call `get_java_symbol` before concluding a method or enum constant does not exist (it lists
  inherited members too).
- Use `search_vaadin_docs` (ui_language `java`, vaadin_version `25.4`), `get_component_java_api`,
  `get_component_styling` and `get_theme_css_properties` for component and theme questions.
- Skills checked in under `.claude/skills/`: `forms-and-validation` for forms and entity editors,
  `frontend-design` for view polish, `theming` for theme CSS, and the others listed there.
- Do not regenerate code that bypasses Vaadin component APIs (accessibility).
