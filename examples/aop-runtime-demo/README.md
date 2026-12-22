# aop-runtime-demo

A small real Spring Boot app used to show the AOP static layer and the
optional runtime agent together.

Static only (default, nothing to run):

```sh
java -jar cinnagraph.jar scan examples/aop-runtime-demo
java -jar cinnagraph.jar trace examples/aop-runtime-demo OrderService
```

The static graph sees both `OldPayService` and `NewPayService`, and the
`LogAspect` intercepts edge from the `@Around` pointcut.

With the runtime layer (opt-in): run the app once with the agent, then
merge. The property `pay.impl` defaults to `new`, so at runtime only
`NewPayService` exists — the merge supersedes the static
`OldPayService` wiring and says so in `conflicts`.

```sh
# build/run with your usual Spring Boot setup, plus:
java -javaagent:cinnagraph.jar=out=runtime.json -jar your-app.jar
java -jar cinnagraph.jar scan examples/aop-runtime-demo --runtime runtime.json
```
