# EdrakQi — source snapshot

Start with [OVERVIEW.md](OVERVIEW.md): what EdrakQi is, how it works and where to read.

A read-only snapshot of EdrakQi's server source, for analysis. It is not the working repository and is not kept in step with it.

- Java 21, Spring Boot, Maven (`./mvnw -o package -DskipTests`).
- `src/main/java/com/isc/edrak`: the service.
- `src/main/resources/db/migration`: the PostgreSQL schema, as Flyway migrations.
- `src/main/resources/application*.yml`: configuration. Every credential is read from the environment; the values here are local development defaults only.

Left out: tests, the web console, documentation and decision records, deployment and operations scripts, seed data and sidecar services.
