# Working rules for Claude (jtroubleshoot)

These add to `/Users/andrew/code/CLAUDE.md`.

## Tests

- Don't run the whole test suite after a change. Run only the test classes for the classes you changed, for example `mvn -o -q test -Dtest='LoggingChatModelTest,ModelTrafficLogTest'`.
- To build the jar for trying the app, skip the tests: `mvn -o -q package -DskipTests`.
- Run the full suite (`mvn -o -q clean package`) only when the user asks for it.
